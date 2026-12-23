package ly.count.sdk.java.ai.anthropic;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;

/**
 * Stands in for an object of the library. It forwards every call to that object; the subclasses step in where a call is
 * recorded.
 */
abstract class Forwarder implements InvocationHandler {
    final Object target;

    /**
     * Forwards to a library object.
     *
     * @param target the library's object
     */
    Forwarder(Object target) {
        this.target = target;
    }

    /**
     * Creates the object that the app gets in place of the library's own.
     *
     * @param type the library's interface
     * @param forwarder what decides about each call
     * @param <T> the interface type
     * @return the object
     */
    static <T> T proxy(Class<T> type, Forwarder forwarder) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, forwarder));
    }

    /**
     * Whether an object is one that this adapter handed out.
     *
     * @param value the object
     * @return {@code true} when it is observed already
     */
    static boolean isObserved(Object value) {
        return value != null && Proxy.isProxyClass(value.getClass()) && Proxy.getInvocationHandler(value) instanceof Forwarder;
    }

    /**
     * Answers the methods of {@code Object} itself, and hands every other call to {@link #handle}. Two stand-ins are equal
     * when their library objects are: the library hands out the same service each time.
     * <p>
     * The library throws an InterruptedException that its interfaces do not declare. A proxy can only wrap it, so the thread
     * keeps the interrupt for the app's code that looks for it.
     *
     * @param self the object that the app has
     * @param method the method called
     * @param args its arguments
     * @return what the call returns
     * @throws Throwable what the library's call throws
     */
    @Override
    public final Object invoke(Object self, Method method, Object[] args) throws Throwable {
        if (method.getDeclaringClass() == Object.class) {
            if ("equals".equals(method.getName())) {
                return isObserved(args[0]) && target.equals(((Forwarder) Proxy.getInvocationHandler(args[0])).target);
            }
            if ("hashCode".equals(method.getName())) {
                return target.hashCode();
            }
            return "Countly observed " + target;
        }
        try {
            return handle(self, method, args == null ? new Object[0] : args);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        }
    }

    /**
     * Handles one call of a library method.
     *
     * @param self the object that the app has
     * @param method the method
     * @param args its arguments
     * @return what the call returns
     * @throws Throwable what the library's call throws
     */
    abstract Object handle(Object self, Method method, Object[] args) throws Throwable;

    /**
     * Makes the call on the library's object.
     *
     * @param method the method
     * @param args its arguments
     * @return what the library returned
     * @throws Throwable what the library threw, as it threw it
     */
    final Object forward(Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /**
     * Makes a call that is not recorded itself. Code that the library's interface has for it runs on the object that the app
     * has, so what it reads there is observed.
     *
     * @param self the object that the app has
     * @param method the method
     * @param args its arguments
     * @return what the library returned
     * @throws Throwable what the library threw
     */
    final Object pass(Object self, Method method, Object[] args) throws Throwable {
        MethodHandle code = interfaceCode(self, method);
        return code == null ? forward(method, args) : code.invokeWithArguments(args);
    }

    /**
     * The code that the library's interface itself has for a method, ready to run on the object that the app has. The library
     * builds most forms of a call on another one, so the calls that this code makes are observed like those of the app.
     *
     * @param self the object that the app has
     * @param method the method
     * @return the code, {@code null} when the library's object has its own, or when this JVM keeps the code from us
     */
    final MethodHandle interfaceCode(Object self, Method method) {
        try {
            if (!method.isDefault() || !target.getClass().getMethod(method.getName(), method.getParameterTypes()).isDefault()) {
                return null;
            }
            Class<?> type = method.getDeclaringClass();
            return privateLookup(type).unreflectSpecial(method, type).asFixedArity().bindTo(self);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            AiAdapterCalls.warn(CountlyAnthropic.ADAPTER, "this form of a call is not recorded: " + method + ", " + e);
            return null;
        }
    }

    /**
     * A lookup that can find the code of an interface method. Java 8 has only a hidden constructor for it.
     *
     * @param type the interface
     * @return the lookup
     * @throws ReflectiveOperationException when the JVM does not allow it
     */
    private static MethodHandles.Lookup privateLookup(Class<?> type) throws ReflectiveOperationException {
        try {
            Method lookup = MethodHandles.class.getMethod("privateLookupIn", Class.class, MethodHandles.Lookup.class);
            return (MethodHandles.Lookup) lookup.invoke(null, type, MethodHandles.lookup());
        } catch (NoSuchMethodException e) {
            Constructor<MethodHandles.Lookup> lookup = MethodHandles.Lookup.class.getDeclaredConstructor(Class.class, int.class);
            lookup.setAccessible(true);
            return lookup.newInstance(type, MethodHandles.Lookup.PRIVATE);
        }
    }
}
