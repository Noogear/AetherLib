package com.aether.trigger.filter;

import java.util.Objects;

public enum AntiAbuseGuard {
    PLACED_BLOCK("ignore-placed-blocks"),
    SILK_TOUCH("ignore-silk-touch"),
    SPAWNER_MOB("ignore-spawner"),
    PVP_COOLDOWN("pvp-victim-cooldown");

    private final String configKey;

    AntiAbuseGuard(String configKey) {
        this.configKey = configKey;
    }

    public String configKey() {
        return configKey;
    }

    public Rule defaultOn() {
        return new Rule(this, true);
    }

    public Rule defaultOff() {
        return new Rule(this, false);
    }

    public record Rule(AntiAbuseGuard guard, boolean defaultEnabled) {
        public Rule {
            Objects.requireNonNull(guard, "guard");
        }
    }
}
