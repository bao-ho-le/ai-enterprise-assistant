package com.enterprise.aiassistant.backend.eval.support;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingStore;
import org.springframework.beans.factory.config.BeanPostProcessor;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

// Bọc các bean ChatModel / EmbeddingModel / EmbeddingStore THẬT bằng JDK proxy chỉ để đo thời gian.
// Mọi lời gọi được chuyển nguyên vẹn cho bean thật (kể cả listener AIUsageListener chạy trong bean thật),
// không thay đổi kết quả. Chỉ dùng trong context đánh giá (EvalContextConfig).
public class StageTimingPostProcessor implements BeanPostProcessor {

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof ChatModel chatModel) {
            return proxy(ChatModel.class, chatModel, method -> "chat".equals(method.getName()) ? "llm" : null);
        }
        if (bean instanceof EmbeddingModel embeddingModel) {
            return proxy(EmbeddingModel.class, embeddingModel,
                    method -> method.getName().startsWith("embed") ? "embedding" : null);
        }
        if (bean instanceof EmbeddingStore<?> store) {
            return proxy(EmbeddingStore.class, store, method -> switch (method.getName()) {
                case "search" -> "retrieval";
                case "add", "addAll" -> "vector_upsert";
                default -> null;
            });
        }
        return bean;
    }

    interface StageResolver {
        String stage(Method method);
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, Object target, StageResolver resolver) {
        InvocationHandler handler = new TimingHandler(target, resolver);
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler);
    }

    private record TimingHandler(Object target, StageResolver resolver) implements InvocationHandler {

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class) {
                if ("equals".equals(method.getName())) {
                    return proxy == args[0];
                }
                if ("hashCode".equals(method.getName())) {
                    return System.identityHashCode(proxy);
                }
                if ("toString".equals(method.getName())) {
                    return "TimingProxy[" + target + "]";
                }
            }
            String stage = resolver.stage(method);
            long start = System.nanoTime();
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            } finally {
                if (stage != null) {
                    CaseCapture.record(stage, System.nanoTime() - start);
                }
            }
        }
    }
}
