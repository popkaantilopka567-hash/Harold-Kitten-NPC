package com.harold.brain;

public enum Mood {
    CALM, HAPPY, PLAYFUL, GRUMPY, SULKING, ANGRY, SCARED, SLEEPY;

    public boolean isBad() {
        return this == GRUMPY || this == SULKING || this == ANGRY;
    }
}
