package dev.cogitor.signal.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reachability of the data access layer for a native image.
 *
 * <p>A mapper is a JDK proxy over its interface, MyBatis builds a result row by reflecting on the record the
 * statement names, and the dynamic SQL of a statement reads the record the repository method was called with.
 * None of that is visible to an image builder, so it is declared here from the files that describe it: the
 * mapper XML of the scanned package binds a statement set to an interface, and the signatures of that
 * interface name every type read off a row or into a query. A new repository, statement or record is therefore
 * covered by this registrar rather than by an entry that has to be remembered.
 */
public class DataLayerRuntimeHints implements RuntimeHintsRegistrar {

    /** The namespace attribute is what ties a statement file to the interface it is read for. */
    private static final Pattern NAMESPACE = Pattern.compile("namespace=\"([^\"]+)\"");

    /**
     * Querying the declared constructors, invoking them and reading their parameter names are three separate
     * grants, and the accessors of a filter record are read reflectively by the dynamic SQL of its statements.
     */
    private static final MemberCategory[] MEMBERS = {
            MemberCategory.INVOKE_DECLARED_CONSTRUCTORS,
            MemberCategory.INTROSPECT_DECLARED_CONSTRUCTORS,
            MemberCategory.INTROSPECT_DECLARED_METHODS,
            MemberCategory.INTROSPECT_PUBLIC_METHODS,
            MemberCategory.INVOKE_PUBLIC_METHODS,
            MemberCategory.ACCESS_DECLARED_FIELDS };

    /** The package {@link MybatisConfig} scans; its interfaces are the mappers. */
    private final String scannedPackage = scannedPackage();

    /** The package above the scanned one, where everything a statement can name lives. */
    private final String appPackage = packageAbove(scannedPackage);

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        Set<Class<?>> types = new LinkedHashSet<>();
        for (Class<?> mapper : mappers(classLoader != null ? classLoader : getClass().getClassLoader())) {
            hints.proxies().registerJdkProxy(mapper);
            collect(mapper, types);
        }
        types.forEach(type -> hints.reflection().registerType(type, MEMBERS));
        // Statements are read by the exact classpath name of the interface they belong to, and the schema by
        // the exact name spring.sql.init gives it; both have to be inside the image to be readable there.
        hints.resources().registerPattern(scannedPackage.replace('.', '/') + "/*.xml");
        hints.resources().registerPattern("db/*.sql");
    }

    /**
     * Walks a mapper and everything its signature names: the parameters and results of its methods, the records
     * declared inside it and, from each type reached, its fields and nested types. Types of a dependency are
     * left to whoever ships them, and the visited set cuts the cycles a message and its replies form.
     */
    private void collect(Class<?> root, Set<Class<?>> visited) {
        Deque<Type> queue = new ArrayDeque<>();
        queue.add(root);
        while (!queue.isEmpty()) {
            for (Class<?> type : namedBy(queue.remove())) {
                if (!type.getName().startsWith(appPackage) || !visited.add(type)) {
                    continue;
                }
                for (Method method : type.getDeclaredMethods()) {
                    queue.add(method.getGenericReturnType());
                    queue.addAll(Arrays.asList(method.getGenericParameterTypes()));
                }
                Arrays.stream(type.getDeclaredFields()).forEach(field -> queue.add(field.getGenericType()));
                Arrays.stream(type.getDeclaredClasses()).forEach(queue::add);
            }
        }
    }

    /**
     * The classes a type denotes: the raw class of {@code List<RuleCondition>} together with its argument, the
     * component of an array, nothing for a type variable.
     */
    private static List<Class<?>> namedBy(Type type) {
        List<Class<?>> classes = new ArrayList<>();
        if (type instanceof Class<?> asClass) {
            classes.add(asClass.isArray() ? asClass.getComponentType() : asClass);
        } else if (type instanceof ParameterizedType asParameterized) {
            classes.addAll(namedBy(asParameterized.getRawType()));
            for (Type argument : asParameterized.getActualTypeArguments()) {
                classes.addAll(namedBy(argument));
            }
        } else if (type instanceof GenericArrayType asArray) {
            classes.addAll(namedBy(asArray.getGenericComponentType()));
        }
        return classes;
    }

    /**
     * Reads the mapper interfaces out of the statement files, so an interface without statements and a
     * statement file without an interface are both impossible to register by accident.
     */
    private List<Class<?>> mappers(ClassLoader classLoader) {
        String location = ResourcePatternResolver.CLASSPATH_ALL_URL_PREFIX + scannedPackage.replace('.', '/')
                + "/*.xml";
        List<Class<?>> mappers = new ArrayList<>();
        try {
            for (Resource statements : new PathMatchingResourcePatternResolver(classLoader)
                    .getResources(location)) {
                String text;
                try (InputStream in = statements.getInputStream()) {
                    text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
                for (Matcher found = NAMESPACE.matcher(text); found.find(); ) {
                    mappers.add(Class.forName(found.group(1), false, classLoader));
                }
            }
        } catch (IOException | ClassNotFoundException failure) {
            throw new IllegalStateException("Cannot read the mapper statements of " + location, failure);
        }
        if (mappers.isEmpty()) {
            throw new IllegalStateException("No statement file found in " + location);
        }
        return mappers;
    }

    private static String scannedPackage() {
        MapperScan scan = MybatisConfig.class.getAnnotation(MapperScan.class);
        if (scan == null || scan.value().length == 0) {
            throw new IllegalStateException("@MapperScan has to name the package it scans");
        }
        return scan.value()[0];
    }

    private static String packageAbove(String packageName) {
        return packageName.substring(0, packageName.lastIndexOf('.') + 1);
    }
}
