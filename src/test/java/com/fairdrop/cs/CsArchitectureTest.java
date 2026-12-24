package com.fairdrop.cs;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.*;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.*;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "com.fairdrop", importOptions = ImportOption.DoNotIncludeTests.class)
class CsArchitectureTest {
    @ArchTest
    static final ArchRule domain =
            classes()
                    .that()
                    .resideInAPackage("com.fairdrop.cs.domain..")
                    .should()
                    .onlyDependOnClassesThat(
                            resideInAnyPackage(
                                    "com.fairdrop.cs.domain..", "com.fairdrop.common", "java.."));

    @ArchTest
    static final ArchRule fcfsBoundary =
            noClasses()
                    .that()
                    .resideInAPackage("com.fairdrop.cs..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAnyPackage(
                            "..fcfs.domain..", "..fcfs.infrastructure..", "..fcfs.interfaces..");

    @ArchTest
    static final ArchRule adapters =
            noClasses()
                    .that()
                    .resideOutsideOfPackage("com.fairdrop.cs..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAPackage("com.fairdrop.cs.infrastructure..");
}
