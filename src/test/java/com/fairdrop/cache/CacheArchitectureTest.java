package com.fairdrop.cache;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.*;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.*;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "com.fairdrop", importOptions = ImportOption.DoNotIncludeTests.class)
class CacheArchitectureTest {
    @ArchTest
    static final ArchRule domain =
            classes()
                    .that()
                    .resideInAPackage("com.fairdrop.cache.domain..")
                    .should()
                    .onlyDependOnClassesThat(
                            resideInAnyPackage(
                                    "com.fairdrop.cache.domain..",
                                    "java.lang..",
                                    "java.security..",
                                    "java.time..",
                                    "java.util.."));

    @ArchTest
    static final ArchRule infrastructure =
            noClasses()
                    .that()
                    .resideOutsideOfPackage("com.fairdrop.cache.infrastructure..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAPackage("com.fairdrop.cache.infrastructure..");

    @ArchTest
    static final ArchRule application =
            noClasses()
                    .that()
                    .resideInAPackage("..cache.application..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAnyPackage("..cache.interfaces..", "..cache.infrastructure..");
}
