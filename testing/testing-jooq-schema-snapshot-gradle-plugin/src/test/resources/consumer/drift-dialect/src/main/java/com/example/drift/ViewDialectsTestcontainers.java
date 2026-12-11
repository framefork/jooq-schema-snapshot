package com.example.drift;

public class ViewDialectsTestcontainers {

    public static class Signatures extends ModelDriftTestcontainers {

        public String dialectId() { return "mysql-view-signatures"; }
    }

    public static class SignaturesDrift extends ModelDriftTestcontainers {

        public String dialectId() { return "mysql-view-signatures-drift"; }
    }

    public static class FullDrift extends ModelDriftTestcontainers {

        public String dialectId() { return "mysql-view-full-drift"; }
    }
}
