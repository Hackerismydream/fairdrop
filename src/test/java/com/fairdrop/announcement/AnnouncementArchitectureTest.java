package com.fairdrop.announcement;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.*;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.*;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "com.fairdrop", importOptions = ImportOption.DoNotIncludeTests.class)
class AnnouncementArchitectureTest {
    @ArchTest
    static final ArchRule domainDependencies =
            classes()
                    .that()
                    .resideInAPackage("com.fairdrop.announcement.domain..")
                    .should()
                    .onlyDependOnClassesThat(
                            com.tngtech.archunit.core.domain.JavaClass.Predicates
                                    .resideInAnyPackage(
                                            "java..",
                                            "com.fairdrop.announcement.domain..",
                                            "com.baomidou.mybatisplus.annotation..",
                                            "com.baomidou.mybatisplus.extension.handlers..",
                                            "org.springframework.stereotype")
                                    .or(
                                            com.tngtech.archunit.core.domain.JavaClass.Predicates
                                                    .equivalentTo(
                                                            com.fasterxml.jackson.databind.JsonNode
                                                                    .class)));

    @ArchTest
    static final ArchRule announcementDoesNotReadGatewayEntities =
            noClasses()
                    .that()
                    .resideInAPackage("com.fairdrop.announcement..")
                    .should()
                    .dependOnClassesThat()
                    .haveFullyQualifiedName("com.fairdrop.ai.domain.AiCall");

    @ArchTest
    static final ArchRule infrastructureIsPrivate =
            noClasses()
                    .that()
                    .resideOutsideOfPackage("com.fairdrop.announcement..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAPackage("com.fairdrop.announcement.infrastructure..");
}
