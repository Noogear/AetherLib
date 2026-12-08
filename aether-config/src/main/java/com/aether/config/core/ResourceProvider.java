package com.aether.config.core;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.Arrays;
import java.util.Objects;

/**
 * Supplies default resource streams (typically {@code plugin::getResource} or {@code ClassLoader::getResourceAsStream}).
 */
@FunctionalInterface
public interface ResourceProvider {

    @Nullable InputStream open(String resourcePath);

    static ResourceProvider fromLocalClassLoader(URLClassLoader classLoader) {
        Objects.requireNonNull(classLoader, "classLoader");
        var localUrls = Arrays.stream(classLoader.getURLs()).map(URL::toExternalForm).toList();
        return path -> {
            if (path == null || path.isEmpty()) return null;
            String normalized = path.startsWith("/") ? path.substring(1) : path;
            var resource = classLoader.findResource(normalized);
            if (resource == null) return null;
            try {
                var connection = resource.openConnection();
                // A URLClassLoader can also search the Class-Path declared by a JAR.
                if (connection instanceof JarURLConnection jar) {
                    if (!localUrls.contains(jar.getJarFileURL().toExternalForm())) return null;
                } else {
                    String source = resource.toExternalForm();
                    if (localUrls.stream().noneMatch(url -> url.endsWith("/") && source.startsWith(url))) return null;
                }
                connection.setUseCaches(false);
                return connection.getInputStream();
            } catch (IOException ignored) {
                return null;
            }
        };
    }

    static ResourceProvider fromClassLoader(ClassLoader classLoader) {
        Objects.requireNonNull(classLoader, "classLoader");
        return path -> {
            if (path == null || path.isEmpty()) {
                return null;
            }
            String normalized = path.startsWith("/") ? path.substring(1) : path;
            return classLoader.getResourceAsStream(normalized);
        };
    }
}
