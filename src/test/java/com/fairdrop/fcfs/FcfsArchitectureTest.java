package com.fairdrop.fcfs;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.*;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.*;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "com.fairdrop", importOptions = ImportOption.DoNotIncludeTests.class)
class FcfsArchitectureTest {
    @ArchTest
    static final ArchRule domain =
            classes()
                    .that()
                    .resideInAPackage("com.fairdrop.fcfs.domain..")
                    .should()
                    .onlyDependOnClassesThat(
                            resideInAnyPackage(
                                    "com.fairdrop.fcfs.domain..",
                                    "java.lang..",
                                    "java.security..",
                                    "java.time..",
                                    "java.util.."));

    @ArchTest
    static final ArchRule infrastructure =
            noClasses()
                    .that()
                    .resideOutsideOfPackage("com.fairdrop.fcfs.infrastructure..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAPackage("com.fairdrop.fcfs.infrastructure..");

    @ArchTest
    static final ArchRule application =
            noClasses()
                    .that()
                    .resideInAPackage("..fcfs.application..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAnyPackage(
                            "..fcfs.interfaces..",
                            "..fcfs.infrastructure..",
                            "..payment.infrastructure..");
}
