package com.chronopulse.starter.registry;

import com.chronopulse.starter.TaskContext;
import com.chronopulse.starter.annotation.ChronoTask;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.util.ReflectionUtils;

/**
 * Finds {@code @ChronoTask} methods on every bean as it is created (spec 2.2 step 1).
 *
 * <p>A {@link BeanPostProcessor} sees each bean after initialization, including the final proxy if
 * aspects apply. It looks the annotations up on the real class behind any proxy, but registers the
 * method as invoked through the bean Spring hands out, so transactions and other aspects still run.
 *
 * <p>It has no constructor dependencies on purpose: post-processors are created very early, and any
 * bean they depend on would be created before the other post-processors are in place, silently
 * missing out on them.
 */
public class ChronoTaskScanner implements BeanPostProcessor {

    private final ChronoTaskRegistry registry = new ChronoTaskRegistry();

    public ChronoTaskRegistry registry() {
        return registry;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        Class<?> targetClass = AopUtils.getTargetClass(bean);
        if (!AnnotationUtils.isCandidateClass(targetClass, ChronoTask.class)) {
            return bean;
        }
        Map<Method, ChronoTask> annotated = MethodIntrospector.selectMethods(targetClass,
                (MethodIntrospector.MetadataLookup<ChronoTask>) method ->
                        AnnotatedElementUtils.findMergedAnnotation(method, ChronoTask.class));
        annotated.forEach((method, spec) -> {
            checkSignature(method, beanName);
            if (AopUtils.isAopProxy(bean) && Modifier.isPrivate(method.getModifiers())) {
                throw new IllegalStateException(("@ChronoTask method %s.%s() is private on a proxied bean: it would run "
                        + "against the proxy instead of your bean. Make it package-private or public.")
                        .formatted(beanName, method.getName()));
            }
            Method invocable = AopUtils.selectInvocableMethod(method, bean.getClass());
            ReflectionUtils.makeAccessible(invocable);
            registry.register(new TaskHandler(beanName, bean, invocable, spec));
        });
        return bean;
    }

    private static void checkSignature(Method method, String beanName) {
        Class<?>[] parameters = method.getParameterTypes();
        boolean ok = parameters.length == 0 || (parameters.length == 1 && parameters[0] == TaskContext.class);
        if (!ok) {
            throw new IllegalStateException("@ChronoTask method %s.%s() must take no parameters or one TaskContext"
                    .formatted(beanName, method.getName()));
        }
    }
}
