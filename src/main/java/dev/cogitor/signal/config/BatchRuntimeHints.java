package dev.cogitor.signal.config;

import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

/**
 * Reachability of the batch job for a native image.
 *
 * <p>A step-scoped bean is built while the step runs, and what it is built from is written as an expression
 * over the step: {@code @Value("#{stepExecution.jobExecutionId}")}. The image builder sees the annotation as
 * text and not as a call, so the types that expression walks are declared here. They are the framework's own,
 * named once, because the expressions that use them are the three lines of the job configuration.
 */
public class BatchRuntimeHints implements RuntimeHintsRegistrar {

    private static final MemberCategory[] MEMBERS = {
            MemberCategory.INTROSPECT_PUBLIC_METHODS,
            MemberCategory.INVOKE_PUBLIC_METHODS };

    /** Where a step-scoped bean starts reading: the step of the running chunk, then its execution. */
    private static final String[] TYPES = {
            "org.springframework.batch.core.scope.context.StepContext",
            "org.springframework.batch.core.step.StepExecution" };

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        ClassLoader loader = classLoader != null ? classLoader : getClass().getClassLoader();
        for (String type : TYPES) {
            hints.reflection().registerTypeIfPresent(loader, type, MEMBERS);
        }
    }
}
