package com.example.rtp.decision;

/** Published after a round of Decisions has committed; {@code decided} is how many RTPs it covered. */
public record RtpsDecided(int decided) {
}
