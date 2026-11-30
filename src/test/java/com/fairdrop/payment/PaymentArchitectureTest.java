package com.fairdrop.payment;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.*;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.*;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "com.fairdrop", importOptions = ImportOption.DoNotIncludeTests.class)
class PaymentArchitectureTest {
    @ArchTest
    static final ArchRule domain =
            classes()
                    .that()
                    .resideInAPackage("com.fairdrop.payment.domain..")
                    .should()
                    .onlyDependOnClassesThat(
                            resideInAnyPackage(
                                    "com.fairdrop.payment.domain..",
                                    "java.lang..",
                                    "java.security..",
                                    "java.time..",
                                    "java.util.."));

    @ArchTest
    static final ArchRule infrastructure =
            noClasses()
                    .that()
                    .resideOutsideOfPackage("com.fairdrop.payment.infrastructure..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAPackage("com.fairdrop.payment.infrastructure..");
}
