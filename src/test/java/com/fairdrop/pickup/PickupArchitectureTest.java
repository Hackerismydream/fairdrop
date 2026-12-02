package com.fairdrop.pickup;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.*;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.*;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "com.fairdrop", importOptions = ImportOption.DoNotIncludeTests.class)
class PickupArchitectureTest {
    @ArchTest
    static final ArchRule domain =
            classes()
                    .that()
                    .resideInAPackage("com.fairdrop.pickup.domain..")
                    .should()
                    .onlyDependOnClassesThat(
                            resideInAnyPackage(
                                    "com.fairdrop.pickup.domain..",
                                    "java.lang..",
                                    "java.security..",
                                    "java.time..",
                                    "java.util.."));

    @ArchTest
    static final ArchRule infrastructure =
            noClasses()
                    .that()
                    .resideOutsideOfPackage("com.fairdrop.pickup.infrastructure..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAPackage("com.fairdrop.pickup.infrastructure..");

    @ArchTest
    static final ArchRule application =
            noClasses()
                    .that()
                    .resideInAPackage("..pickup.application..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAnyPackage("..pickup.interfaces..", "..pickup.infrastructure..");
}
