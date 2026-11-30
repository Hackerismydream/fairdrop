package com.fairdrop.draw;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "com.fairdrop", importOptions = ImportOption.DoNotIncludeTests.class)
class DrawLayeringArchitectureTest {
    @ArchTest
    static final ArchRule dependenciesOfDrawCannotDependOnDraw = noClasses().that()
            .resideInAnyPackage("com.fairdrop.drop..", "com.fairdrop.registration..",
                    "com.fairdrop.skin..", "com.fairdrop.auth..", "com.fairdrop.common..",
                    "com.fairdrop.config..", "com.fairdrop.user..")
            .should().dependOnClassesThat().resideInAPackage("com.fairdrop.draw..");
}
