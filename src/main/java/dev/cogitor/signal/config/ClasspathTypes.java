package dev.cogitor.signal.config;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * The class names a classpath pattern covers.
 *
 * <p>Names are cut out of the classpath path a class file was found at instead of loading or reading it, so a
 * registrar can name a class of a bytecode version newer than the one building the image, and so that a type
 * added later is covered by the pattern rather than by an entry that has to be remembered.
 */
final class ClasspathTypes {

    private ClasspathTypes() {
    }

    /**
     * Binary names of the classes matched by {@code pattern}, which has to end in {@code .class} and to hold at
     * least one {@code *} so that the text before it identifies where in the found path the name begins.
     */
    static List<String> named(ClassLoader classLoader, String pattern) {
        String anchor = pattern.substring(0, pattern.indexOf('*'));
        List<String> names = new ArrayList<>();
        try {
            for (Resource found : new PathMatchingResourcePatternResolver(classLoader)
                    .getResources(ResourcePatternResolver.CLASSPATH_ALL_URL_PREFIX + pattern)) {
                String path = found.getURL().toString();
                int at = path.lastIndexOf(anchor);
                if (at < 0) {
                    continue;
                }
                String name = path.substring(at, path.length() - ".class".length()).replace('/', '.');
                if (!name.endsWith(".package-info") && !name.endsWith(".module-info")) {
                    names.add(name);
                }
            }
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot read the classes covered by " + pattern, failure);
        }
        return names;
    }
}
