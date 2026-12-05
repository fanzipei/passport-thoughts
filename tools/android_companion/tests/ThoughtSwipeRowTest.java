package io.github.passportlink.test;

public final class ThoughtSwipeRowTest {
    public static void main(String[] args) {
        assert !ThoughtSwipeRow.shouldCapture(-4, 0, 8, false);
        assert !ThoughtSwipeRow.shouldCapture(-15, 24, 8, false);
        assert !ThoughtSwipeRow.shouldCapture(24, 0, 8, false);
        assert ThoughtSwipeRow.shouldCapture(-24, 4, 8, false);
        assert ThoughtSwipeRow.shouldCapture(24, 4, 8, true);
        assert !ThoughtSwipeRow.shouldOpen(0, 0, false);
        assert !ThoughtSwipeRow.shouldOpen(59, 200, false);
        assert ThoughtSwipeRow.shouldOpen(61, 200, false);
        assert !ThoughtSwipeRow.shouldOpen(135, 200, true);
        assert ThoughtSwipeRow.shouldOpen(145, 200, true);
        System.out.println("Thought swipe direction, slop, and settle thresholds: PASS");
    }
}
