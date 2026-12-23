package org.blackhuhu.commandsystem.backend.command;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 指令中取得的框架阶段。把来源绑定到每个回调本身，兼容已完成阶段、异步组合和指定执行器。
 * 只镜像上游的完成结果，放弃等待不取消实际工作。派生阶段及 toCompletableFuture 也保留来源。
 */
final class CommandStage<T> extends CompletableFuture<T> {
    private final CommandScope source;
    private CommandStage(CommandScope source) { this.source = source; }

    CommandStage(CommandScope source, CompletionStage<T> stage) {
        this(source);
        stage.whenComplete((value, error) -> {
            if (error == null) complete(value);
            else completeExceptionally(error);
        });
    }

    @Override public <U> CompletableFuture<U> newIncompleteFuture() { return new CommandStage<>(source); }

    private Runnable run(Runnable fn) {
        Objects.requireNonNull(fn);
        return () -> { try (var ignored = source.enter()) { fn.run(); } };
    }

    private <A, R> Function<A, R> map(Function<A, R> fn) {
        Objects.requireNonNull(fn);
        return a -> { try (var ignored = source.enter()) { return fn.apply(a); } };
    }

    private <A> Consumer<A> consume(Consumer<A> fn) {
        Objects.requireNonNull(fn);
        return a -> { try (var ignored = source.enter()) { fn.accept(a); } };
    }

    private <A, B, R> BiFunction<A, B, R> combine(BiFunction<A, B, R> fn) {
        Objects.requireNonNull(fn);
        return (a, b) -> { try (var ignored = source.enter()) { return fn.apply(a, b); } };
    }

    private <A, B> BiConsumer<A, B> accept(BiConsumer<A, B> fn) {
        Objects.requireNonNull(fn);
        return (a, b) -> { try (var ignored = source.enter()) { fn.accept(a, b); } };
    }

    @Override public <U> CompletableFuture<U> thenApply(Function<? super T, ? extends U> fn) {
        return super.thenApply(map(fn));
    }

    @Override public <U> CompletableFuture<U> thenApplyAsync(Function<? super T, ? extends U> fn) {
        return super.thenApplyAsync(map(fn));
    }

    @Override public <U> CompletableFuture<U> thenApplyAsync(Function<? super T, ? extends U> fn, Executor executor) {
        return super.thenApplyAsync(map(fn), executor);
    }

    @Override public CompletableFuture<Void> thenAccept(Consumer<? super T> fn) {
        return super.thenAccept(consume(fn));
    }

    @Override public CompletableFuture<Void> thenAcceptAsync(Consumer<? super T> fn) {
        return super.thenAcceptAsync(consume(fn));
    }

    @Override public CompletableFuture<Void> thenAcceptAsync(Consumer<? super T> fn, Executor executor) {
        return super.thenAcceptAsync(consume(fn), executor);
    }

    @Override public CompletableFuture<Void> thenRun(Runnable fn) {
        return super.thenRun(run(fn));
    }

    @Override public CompletableFuture<Void> thenRunAsync(Runnable fn) {
        return super.thenRunAsync(run(fn));
    }

    @Override public CompletableFuture<Void> thenRunAsync(Runnable fn, Executor executor) {
        return super.thenRunAsync(run(fn), executor);
    }

    @Override public <U, V> CompletableFuture<V> thenCombine(
            CompletionStage<? extends U> other, BiFunction<? super T, ? super U, ? extends V> fn) {
        return super.thenCombine(other, combine(fn));
    }

    @Override public <U, V> CompletableFuture<V> thenCombineAsync(
            CompletionStage<? extends U> other, BiFunction<? super T, ? super U, ? extends V> fn) {
        return super.thenCombineAsync(other, combine(fn));
    }

    @Override public <U, V> CompletableFuture<V> thenCombineAsync(
            CompletionStage<? extends U> other, BiFunction<? super T, ? super U, ? extends V> fn, Executor executor) {
        return super.thenCombineAsync(other, combine(fn), executor);
    }

    @Override public <U> CompletableFuture<Void> thenAcceptBoth(
            CompletionStage<? extends U> other, BiConsumer<? super T, ? super U> fn) {
        return super.thenAcceptBoth(other, accept(fn));
    }

    @Override public <U> CompletableFuture<Void> thenAcceptBothAsync(
            CompletionStage<? extends U> other, BiConsumer<? super T, ? super U> fn) {
        return super.thenAcceptBothAsync(other, accept(fn));
    }

    @Override public <U> CompletableFuture<Void> thenAcceptBothAsync(
            CompletionStage<? extends U> other, BiConsumer<? super T, ? super U> fn, Executor executor) {
        return super.thenAcceptBothAsync(other, accept(fn), executor);
    }

    @Override public CompletableFuture<Void> runAfterBoth(CompletionStage<?> other, Runnable fn) {
        return super.runAfterBoth(other, run(fn));
    }

    @Override public CompletableFuture<Void> runAfterBothAsync(CompletionStage<?> other, Runnable fn) {
        return super.runAfterBothAsync(other, run(fn));
    }

    @Override public CompletableFuture<Void> runAfterBothAsync(
            CompletionStage<?> other, Runnable fn, Executor executor) {
        return super.runAfterBothAsync(other, run(fn), executor);
    }

    @Override public <U> CompletableFuture<U> applyToEither(
            CompletionStage<? extends T> other, Function<? super T, U> fn) {
        return super.applyToEither(other, map(fn));
    }

    @Override public <U> CompletableFuture<U> applyToEitherAsync(
            CompletionStage<? extends T> other, Function<? super T, U> fn) {
        return super.applyToEitherAsync(other, map(fn));
    }

    @Override public <U> CompletableFuture<U> applyToEitherAsync(
            CompletionStage<? extends T> other, Function<? super T, U> fn, Executor executor) {
        return super.applyToEitherAsync(other, map(fn), executor);
    }

    @Override public CompletableFuture<Void> acceptEither(
            CompletionStage<? extends T> other, Consumer<? super T> fn) {
        return super.acceptEither(other, consume(fn));
    }

    @Override public CompletableFuture<Void> acceptEitherAsync(
            CompletionStage<? extends T> other, Consumer<? super T> fn) {
        return super.acceptEitherAsync(other, consume(fn));
    }

    @Override public CompletableFuture<Void> acceptEitherAsync(
            CompletionStage<? extends T> other, Consumer<? super T> fn, Executor executor) {
        return super.acceptEitherAsync(other, consume(fn), executor);
    }

    @Override public CompletableFuture<Void> runAfterEither(CompletionStage<?> other, Runnable fn) {
        return super.runAfterEither(other, run(fn));
    }

    @Override public CompletableFuture<Void> runAfterEitherAsync(CompletionStage<?> other, Runnable fn) {
        return super.runAfterEitherAsync(other, run(fn));
    }

    @Override public CompletableFuture<Void> runAfterEitherAsync(
            CompletionStage<?> other, Runnable fn, Executor executor) {
        return super.runAfterEitherAsync(other, run(fn), executor);
    }

    @Override public <U> CompletableFuture<U> thenCompose(Function<? super T, ? extends CompletionStage<U>> fn) {
        return super.thenCompose(map(fn));
    }

    @Override public <U> CompletableFuture<U> thenComposeAsync(Function<? super T, ? extends CompletionStage<U>> fn) {
        return super.thenComposeAsync(map(fn));
    }

    @Override public <U> CompletableFuture<U> thenComposeAsync(
            Function<? super T, ? extends CompletionStage<U>> fn, Executor executor) {
        return super.thenComposeAsync(map(fn), executor);
    }

    @Override public <U> CompletableFuture<U> handle(BiFunction<? super T, Throwable, ? extends U> fn) {
        return super.handle(combine(fn));
    }

    @Override public <U> CompletableFuture<U> handleAsync(BiFunction<? super T, Throwable, ? extends U> fn) {
        return super.handleAsync(combine(fn));
    }

    @Override public <U> CompletableFuture<U> handleAsync(
            BiFunction<? super T, Throwable, ? extends U> fn, Executor executor) {
        return super.handleAsync(combine(fn), executor);
    }

    @Override public CompletableFuture<T> whenComplete(BiConsumer<? super T, ? super Throwable> fn) {
        return super.whenComplete(accept(fn));
    }

    @Override public CompletableFuture<T> whenCompleteAsync(BiConsumer<? super T, ? super Throwable> fn) {
        return super.whenCompleteAsync(accept(fn));
    }

    @Override public CompletableFuture<T> whenCompleteAsync(
            BiConsumer<? super T, ? super Throwable> fn, Executor executor) {
        return super.whenCompleteAsync(accept(fn), executor);
    }

    @Override public CompletableFuture<T> exceptionally(Function<Throwable, ? extends T> fn) {
        return super.exceptionally(map(fn));
    }

    @Override public CompletableFuture<T> exceptionallyAsync(Function<Throwable, ? extends T> fn) {
        return super.exceptionallyAsync(map(fn));
    }

    @Override public CompletableFuture<T> exceptionallyAsync(Function<Throwable, ? extends T> fn, Executor executor) {
        return super.exceptionallyAsync(map(fn), executor);
    }

    @Override public CompletableFuture<T> exceptionallyCompose(Function<Throwable, ? extends CompletionStage<T>> fn) {
        return super.exceptionallyCompose(map(fn));
    }

    @Override public CompletableFuture<T> exceptionallyComposeAsync(
            Function<Throwable, ? extends CompletionStage<T>> fn) {
        return super.exceptionallyComposeAsync(map(fn));
    }

    @Override public CompletableFuture<T> exceptionallyComposeAsync(
            Function<Throwable, ? extends CompletionStage<T>> fn, Executor executor) {
        return super.exceptionallyComposeAsync(map(fn), executor);
    }
}
