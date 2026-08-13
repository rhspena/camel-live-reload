package com.example;

import groovy.lang.GroovyClassLoader;
import org.apache.camel.CamelContext;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.model.Model;
import org.apache.camel.model.ProcessorDefinition;
import org.apache.camel.model.RouteDefinition;
import org.apache.camel.model.ToDefinition;
import org.apache.camel.model.ToDynamicDefinition;
import org.apache.camel.spi.Resource;
import org.apache.camel.support.PluginHelper;
import org.apache.camel.support.ResourceHelper;
import org.codehaus.groovy.control.CompilationFailedException;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.util.List;

public class RouteValidator {
    public static void validate(byte[] xmlBytes, String fileName, CamelContext activeContext)
            throws IllegalArgumentException {
        Document doc;
        try {
            DocumentBuilderFactory dbFactory = DocumentBuilderFactory.newInstance();
            dbFactory.setNamespaceAware(true);
            dbFactory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);

            DocumentBuilder dBuilder = dbFactory.newDocumentBuilder();
            doc = dBuilder.parse(new ByteArrayInputStream(xmlBytes));
        } catch (Exception e) {
            throw new IllegalArgumentException("Estructura XML sintácticamente mal formada: " + e.getMessage(), e);
        }

        String rootNode = doc.getDocumentElement().getLocalName();
        if (!"routes".equals(rootNode) && !"route".equals(rootNode)) {
            throw new IllegalArgumentException(
                    "Nodo raíz inválido. Se esperaba <routes> o <route>, pero se encontró <" + rootNode + ">");
        }

        NodeList groovyNodes = doc.getElementsByTagName("groovy");
        if (groovyNodes.getLength() > 0) {
            try (GroovyClassLoader groovyClassLoader = new GroovyClassLoader()) {
                for (int i = 0; i < groovyNodes.getLength(); i++) {
                    String scriptGroovy = groovyNodes.item(i).getTextContent();
                    if (scriptGroovy != null && !scriptGroovy.trim().isEmpty()) {
                        try {
                            groovyClassLoader.parseClass(scriptGroovy);
                        } catch (CompilationFailedException e) {
                            throw new IllegalArgumentException(
                                    "Error de sintaxis en Groovy (bloque " + (i + 1) + "): " + e.getMessage(), e);
                        }
                    }
                }
            } catch (Exception e) {
                if (e instanceof IllegalArgumentException) {
                    throw (IllegalArgumentException) e;
                }
                throw new IllegalArgumentException("Error al validar código Groovy: " + e.getMessage(), e);
            }
        }

        try (CamelContext tempContext = new DefaultCamelContext()) {
            Resource resource = ResourceHelper.fromBytes(fileName, xmlBytes);
            PluginHelper.getRoutesLoader(tempContext).loadRoutes(resource);

            List<RouteDefinition> routeDefinitions = tempContext.getCamelContextExtension()
                    .getContextPlugin(Model.class)
                    .getRouteDefinitions();

            for (RouteDefinition routeDef : routeDefinitions) {
                validateRouteEndpoints(activeContext, routeDef);
            }

        } catch (Exception e) {
            if (e instanceof IllegalArgumentException) {
                throw (IllegalArgumentException) e;
            }
            throw new IllegalArgumentException(
                    "Error en el modelo DSL o en los componentes de la ruta: " + e.getMessage(), e);
        }
    }

    private static void validateRouteEndpoints(CamelContext activeContext, RouteDefinition route) {
        // Validar el origen (from)
        if (route.getInput() != null) {
            validateUri(activeContext, route.getInput().getEndpointUri(), false);
        }

        validateProcessors(activeContext, route.getOutputs());
    }

    private static void validateProcessors(CamelContext activeContext, List<ProcessorDefinition<?>> outputs) {
        if (outputs == null)
            return;

        for (ProcessorDefinition<?> proc : outputs) {
            if (proc instanceof ToDefinition to) {
                validateUri(activeContext, to.getEndpointUri(), false);
            } else if (proc instanceof ToDynamicDefinition toD) {
                validateUri(activeContext, toD.getUri(), true);
            }

            validateProcessors(activeContext, proc.getOutputs());
        }
    }

    private static void validateUri(CamelContext activeContext, String uri, boolean isDynamic) {
        if (uri == null || uri.trim().isEmpty()) {
            throw new IllegalArgumentException("Se encontró un endpoint con URI vacía.");
        }

        if (isDynamic) {

            String scheme = uri.contains(":") ? uri.substring(0, uri.indexOf(":")) : uri;
            try {
                scheme = activeContext.resolvePropertyPlaceholders(scheme);
            } catch (Exception ignored) {
            }

            if (activeContext.getComponent(scheme) == null) {
                throw new IllegalArgumentException("No existe el componente de Camel para el esquema dinámico: '"
                        + scheme + "' (URI: " + uri + ")");
            }
        } else {
            try {
                activeContext.getEndpoint(uri);
            } catch (Exception e) {
                throw new IllegalArgumentException("No se pudo resolver el endpoint '" + uri + "': " + e.getMessage(),
                        e);
            }
        }
    }

}
