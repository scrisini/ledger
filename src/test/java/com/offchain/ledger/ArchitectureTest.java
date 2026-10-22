package com.offchain.ledger;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

/**
 * Keeps the package structure from the README design guide: dependencies point one way,
 * from web, through service and persistence, down to model and metrics.
 */
@AnalyzeClasses(packages = "com.offchain.ledger", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule packagesHaveNoCycles =
            slices().matching("com.offchain.ledger.(*)..").should().beFreeOfCycles();

    @ArchTest
    static final ArchRule modelDependsOnNoOtherPackage =
            noClasses().that().resideInAPackage("com.offchain.ledger.model..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.offchain.ledger.config..", "com.offchain.ledger.metrics..",
                            "com.offchain.ledger.persistence..", "com.offchain.ledger.service..",
                            "com.offchain.ledger.web..");

    @ArchTest
    static final ArchRule metricsDependsOnNoOtherPackage =
            noClasses().that().resideInAPackage("com.offchain.ledger.metrics..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.offchain.ledger.config..", "com.offchain.ledger.model..",
                            "com.offchain.ledger.persistence..", "com.offchain.ledger.service..",
                            "com.offchain.ledger.web..");

    @ArchTest
    static final ArchRule loggingDependsOnNoOtherPackage =
            noClasses().that().resideInAPackage("com.offchain.ledger.logging..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.offchain.ledger.config..", "com.offchain.ledger.metrics..",
                            "com.offchain.ledger.model..", "com.offchain.ledger.persistence..",
                            "com.offchain.ledger.service..", "com.offchain.ledger.web..");

    @ArchTest
    static final ArchRule onlyWebKnowsAboutHttp =
            noClasses().that().resideOutsideOfPackage("com.offchain.ledger.web..")
                    .should().dependOnClassesThat().resideInAPackage("io.micronaut.http..");

    @ArchTest
    static final ArchRule nothingDependsOnWeb =
            noClasses().that().resideOutsideOfPackage("com.offchain.ledger.web..")
                    .should().dependOnClassesThat().resideInAPackage("com.offchain.ledger.web..");
}
