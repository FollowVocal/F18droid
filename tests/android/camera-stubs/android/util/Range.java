package android.util;
public final class Range<T extends Comparable<? super T>> {
    private final T lower, upper;
    public Range(T lower) { this(lower, lower); }
    public Range(T lower, T upper) { this.lower = lower; this.upper = upper; }
    public T getLower() { return lower; }
    public T getUpper() { return upper; }
}
