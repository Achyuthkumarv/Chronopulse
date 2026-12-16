package com.chronopulse.starter.registry;

import com.chronopulse.starter.TaskContext;
import com.chronopulse.starter.annotation.ChronoTask;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * One {@code @ChronoTask} method, ready to call.
 *
 * @param beanName the Spring bean that declares it, for error messages
 * @param bean     the bean instance (possibly a proxy, so aspects such as transactions still apply)
 * @param method   the method to invoke on {@code bean}
 * @param spec     the annotation
 */
public record TaskHandler(String beanName, Object bean, Method method, ChronoTask spec) {

    /**
     * @throws InvocationTargetException wrapping whatever the step itself threw
     */
    public Object invoke(TaskContext context) throws InvocationTargetException, IllegalAccessException {
        return method.getParameterCount() == 0 ? method.invoke(bean) : method.invoke(bean, context);
    }

    public String describe() {
        return beanName + "." + method.getName() + "()";
    }
}
