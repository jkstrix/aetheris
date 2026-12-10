package com.comedymonkey.aetheris.testing;

import java.lang.reflect.Proxy;
import com.comedymonkey.aetheris.terrain.SunTracer;

/** A ray tracer that does nothing and answers nothing: for a renderer that only has to be given one. */
public final class IdleTracer {
	private IdleTracer() {}

	public static SunTracer make() {
		return (SunTracer) Proxy.newProxyInstance(SunTracer.class.getClassLoader(), new Class<?>[] {SunTracer.class}, (proxy, method, arguments) -> {
			if (method.isDefault())
				return java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, arguments);
			Class<?> type = method.getReturnType();
			if (type == boolean.class)
				return false;
			if (type == int.class)
				return 0;
			if (type == long.class)
				return 0L;
			if (type == float.class)
				return 0f;
			if (type == double.class)
				return 0d;
			return null;
		});
	}
}
