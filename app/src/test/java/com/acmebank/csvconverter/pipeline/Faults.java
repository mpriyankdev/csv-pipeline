package com.acmebank.csvconverter.pipeline;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

/**
 * Fault injection for lifecycle tests: wraps a port (JobStore, ObjectStore, ...) in a dynamic proxy that
 * runs a one-shot action just BEFORE a named operation, e.g. {@code "ObjectStore.copyIfUnchanged"}.
 * The action can throw (a crash at that step) or change the world (the partner re-uploads mid-processing).
 * Uploads returned by a wrapped ObjectStore are wrapped too ({@code "Upload.commit"}).
 */
public final class Faults {

    /** A hard kill (Lambda timeout, OOM): an Error, so the processor's error handling does not run. */
    public static final class Killed extends Error {
        public Killed(String operation) {
            super("killed before " + operation, null, false, false);
        }
    }

    @FunctionalInterface
    public interface Action {
        void run();
    }

    private final Map<String, Action> once = new HashMap<>();

    public synchronized void onceBefore(String operation, Action action) {
        once.put(operation, action);
    }

    public void crashBefore(String operation) {
        onceBefore(operation, () -> {
            throw new IllegalStateException("injected failure before " + operation);
        });
    }

    public void killBefore(String operation) {
        onceBefore(operation, () -> {
            throw new Killed(operation);
        });
    }

    @SuppressWarnings("unchecked")
    public <T> T wrap(Class<T> type, T target) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            if (method.getDeclaringClass() != Object.class) {
                Action action;
                synchronized (this) {
                    action = once.remove(type.getSimpleName() + "." + method.getName()); // one-shot, before running
                }
                if (action != null) {
                    action.run();
                }
            }
            Object result;
            try {
                result = method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
            if (result instanceof ObjectStore.Upload upload && type != ObjectStore.Upload.class) {
                return wrap(ObjectStore.Upload.class, upload);
            }
            return result;
        });
    }
}
