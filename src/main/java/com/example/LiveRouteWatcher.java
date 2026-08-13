package com.example;

import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.apache.camel.CamelContext;
import org.apache.camel.Route;
import org.apache.camel.spi.Resource;
import org.apache.camel.support.PluginHelper;
import org.apache.camel.support.ResourceHelper;
import org.jboss.logging.Logger;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.io.IOException;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@ApplicationScoped
public class LiveRouteWatcher {

    private static final Logger LOG = Logger.getLogger(LiveRouteWatcher.class);

    @ConfigProperty(name = "reload.path")
    String PATH;

    @Inject
    CamelContext camelContext;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    void onStart(@Observes StartupEvent ev) {
        executor.submit(this::watchForChanges);
    }

    private void watchForChanges() {
        try {
            WatchService watchService = FileSystems.getDefault().newWatchService();
            Path path = Paths.get(PATH);

            if (!Files.exists(path)) {
                Files.createDirectories(path);
            }

            path.register(watchService, StandardWatchEventKinds.ENTRY_MODIFY);
            LOG.info("Live Reload activo. Monitoreando cambios en: " + path.toAbsolutePath());

            WatchKey key;
            while ((key = watchService.take()) != null) {
                for (WatchEvent<?> event : key.pollEvents()) {
                    Path changedFile = (Path) event.context();

                    LOG.info("Cambio detectado en " + changedFile + ". Iniciando Live Reload...");
                    Thread.sleep(500);
                    reloadRoutes(changedFile.getFileName().toString());
                }
                key.reset();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            LOG.error("Error en el servicio de monitoreo de archivos", e);
        }
    }

    private synchronized void reloadRoutes(String fileName) {
        try {
            Path fullPath = Paths.get(PATH, fileName);
            if (!Files.exists(fullPath)) {
                LOG.warn("No se pudo cargar la ruta: El archivo " + fullPath.toAbsolutePath() + " no existe.");
                return;
            }

            String routeId = fileName.replace(".xml", "");

            byte[] xmlBytes = Files.readAllBytes(fullPath);

            try {
                RouteValidator.validate(xmlBytes, fileName, camelContext);
            } catch (IllegalArgumentException valEx) {
                throw new Exception("{\"error\": \"Recarga cancelada. El archivo " + routeId
                        + ".xml no pasó la validación: "
                        + valEx.getMessage().replace("\"", "'") + "\"}");
            }

            if (camelContext.getRoute(routeId) != null) {
                camelContext.getRouteController().stopRoute(routeId);
                camelContext.removeRoute(routeId);
                LOG.info("Ruta previa eliminada de memoria: " + routeId);
            }

            Resource resource = ResourceHelper.fromBytes(fileName, xmlBytes);
            PluginHelper.getRoutesLoader(camelContext).loadRoutes(resource);

            LOG.info("¡Ruta '" + routeId + "' cargada/actualizada con éxito!");

        } catch (Exception e) {
            LOG.error("Error al procesar el archivo XML de rutas", e);
        }
    }
}