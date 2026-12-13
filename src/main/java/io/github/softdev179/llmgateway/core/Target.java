package io.github.softdev179.llmgateway.core;

/** One step of a route: which provider, and which of its models. Written "provider:model" in config. */
public record Target(String provider, String model) {

    public static Target parse(String spec) {
        int i = spec == null ? -1 : spec.indexOf(':');
        if (i <= 0 || i == spec.length() - 1) {
            throw new IllegalArgumentException("route target must look like 'provider:model', got '" + spec + "'");
        }
        return new Target(spec.substring(0, i).trim(), spec.substring(i + 1).trim());
    }

    @Override
    public String toString() {
        return provider + ":" + model;
    }
}
