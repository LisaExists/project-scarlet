package dev.projectscarlet.hooks;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable set of executable targets resolved from the currently installed Netflix APK.
 *
 * <p>These objects are scoped to one Netflix process and its ClassLoader. Persist only the
 * symbolic names and APK fingerprint; rebuild this object when the process starts.
 */
public final class NetflixRuntimeTargets {
    private final Map<String, Class<?>> classes;
    private final Map<String, Method> methods;
    private final Map<String, Field> fields;
    private final Map<String, Constructor<?>> constructors;
    private final Map<Integer, String> resourceColorRoles;
    public final int playerRootViewId;

    NetflixRuntimeTargets(Map<String, Class<?>> classes,
                          Map<String, Method> methods,
                          Map<String, Field> fields,
                          Map<String, Constructor<?>> constructors,
                          Map<Integer, String> resourceColorRoles,
                          int playerRootViewId) {
        this.classes = immutableCopy(classes);
        this.methods = immutableCopy(methods);
        this.fields = immutableCopy(fields);
        this.constructors = immutableCopy(constructors);
        this.resourceColorRoles = Collections.unmodifiableMap(
                new LinkedHashMap<>(resourceColorRoles == null
                        ? Collections.emptyMap() : resourceColorRoles));
        this.playerRootViewId = playerRootViewId;
    }

    private static <T> Map<String, T> immutableCopy(Map<String, T> source) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(
                source == null ? Collections.emptyMap() : source));
    }

    public Class<?> getClassTarget(String key) {
        return classes.get(key);
    }

    public Method getMethodTarget(String key) {
        return methods.get(key);
    }

    public Field getFieldTarget(String key) {
        return fields.get(key);
    }

    public Constructor<?> getConstructorTarget(String key) {
        return constructors.get(key);
    }

    public Map<String, Class<?>> getClasses() {
        return classes;
    }

    public Map<String, Method> getMethods() {
        return methods;
    }

    public Map<String, Field> getFields() {
        return fields;
    }

    public Map<String, Constructor<?>> getConstructors() {
        return constructors;
    }

    public Map<Integer, String> getResourceColorRoles() {
        return resourceColorRoles;
    }

    public String getResourceColorRole(int resId) {
        return resourceColorRoles.get(resId);
    }

    public int getPlayerRootViewId() {
        return playerRootViewId;
    }

    public int totalTargetCount() {
        return classes.size() + methods.size() + fields.size() + constructors.size();
    }

    public boolean hasClass(String key) {
        return classes.containsKey(key);
    }

    public boolean hasMethod(String key) {
        return methods.containsKey(key);
    }

    public boolean hasField(String key) {
        return fields.containsKey(key);
    }

    public boolean hasConstructor(String key) {
        return constructors.containsKey(key);
    }

    public boolean hasAllMethods(String... keys) {
        if (keys == null) return true;
        for (String key : keys) {
            if (!methods.containsKey(key)) return false;
        }
        return true;
    }

    public boolean hasAllClasses(String... keys) {
        if (keys == null) return true;
        for (String key : keys) {
            if (!classes.containsKey(key)) return false;
        }
        return true;
    }

    public boolean isEmpty() {
        return classes.isEmpty() && methods.isEmpty() && fields.isEmpty()
                && constructors.isEmpty();
    }
}
