package com.fairdrop.ai;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.*;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.*;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "com.fairdrop", importOptions = ImportOption.DoNotIncludeTests.class)
class AiArchitectureTest {
    @ArchTest
    static final ArchRule domainDependencies =
            classes()
                    .that()
                    .resideInAPackage("..ai.domain..")
                    .should()
                    .onlyDependOnClassesThat(
                            com.tngtech.archunit.core.domain.JavaClass.Predicates
                                    .resideInAnyPackage(
                                            "java..",
                                            "..ai.domain..",
                                            "com.baomidou.mybatisplus.annotation..",
                                            "com.baomidou.mybatisplus.extension.handlers..",
                                            "org.springframework.stereotype")
                                    .or(
                                            com.tngtech.archunit.core.domain.JavaClass.Predicates
                                                    .equivalentTo(
                                                            com.fasterxml.jackson.databind.JsonNode
                                                                    .class)));

    @ArchTest
    static final ArchRule infrastructureIsPrivate =
            noClasses()
                    .that()
                    .resideOutsideOfPackage("..ai..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAPackage("..ai.infrastructure..");
}
