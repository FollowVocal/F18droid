package android.util;
public final class Range<T extends Comparable<? super T>> {
    private final T lower;
    public Range(T lower) { this.lower = lower; }
    public T getLower() { return lower; }
}
