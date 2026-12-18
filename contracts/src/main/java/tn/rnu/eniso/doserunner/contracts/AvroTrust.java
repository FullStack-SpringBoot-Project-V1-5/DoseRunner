package tn.rnu.eniso.doserunner.contracts;

import org.apache.avro.util.ClassSecurityValidator;
import org.apache.avro.util.ClassSecurityValidator.ClassSecurityPredicate;

public final class AvroTrust {

    public static final String CONTRACTS_PACKAGE = "tn.rnu.eniso.doserunner.contracts.";

    private static volatile boolean installed;

    public static synchronized void install() {
        if (installed) {
            return;
        }
        ClassSecurityPredicate previous = ClassSecurityValidator.getGlobal();
        ClassSecurityPredicate contracts = clazz -> clazz.getName().startsWith(CONTRACTS_PACKAGE);
        ClassSecurityValidator.setGlobal(ClassSecurityValidator.composite(previous, contracts));
        installed = true;
    }

    private AvroTrust() {
    }
}
