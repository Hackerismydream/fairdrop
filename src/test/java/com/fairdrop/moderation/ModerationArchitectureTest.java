package com.fairdrop.moderation;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.*;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.*;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "com.fairdrop", importOptions = ImportOption.DoNotIncludeTests.class)
class ModerationArchitectureTest {
    @ArchTest
    static final ArchRule domain =
            classes()
                    .that()
                    .resideInAPackage("com.fairdrop.moderation.domain..")
                    .should()
                    .onlyDependOnClassesThat(
                            resideInAnyPackage(
                                    "java..",
                                    "com.fairdrop.moderation.domain..",
                                    "com.baomidou.mybatisplus.annotation.."));

    @ArchTest
    static final ArchRule infrastructure =
            noClasses()
                    .that()
                    .resideOutsideOfPackage("com.fairdrop.moderation..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAPackage("com.fairdrop.moderation.infrastructure..");
}
