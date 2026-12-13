package com.acmebank.csvconverter;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/** Architecture rules as tests: they fail the build instead of relying on code review to notice. */
class ArchitectureTest {

    private final JavaClasses production = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.acmebank.csvconverter");

    @Test
    void domainDependsOnlyOnTheJdkAndFastCsv() {
        classes().that().resideInAPackage("..domain..")
                .should().onlyDependOnClassesThat()
                .resideInAnyPackage("java..", "de.siegmar.fastcsv..", "com.acmebank.csvconverter.domain..")
                .because("the conversion rules must be testable and reusable without Spring or AWS (ADR 0003)")
                .check(production);
    }

    @Test
    void onlyTheAwsAdaptersUseTheAwsSdk() {
        noClasses().that().resideOutsideOfPackage("..aws..")
                .should().dependOnClassesThat().resideInAPackage("software.amazon.awssdk..")
                .because("the lifecycle talks to ports (JobStore, ObjectStore, ResultPublisher), so it can be "
                        + "tested with fakes and the AWS details stay in one place (ADR 0010)")
                .check(production);
    }

    @Test
    void theLifecycleDoesNotDependOnTheAdapters() {
        noClasses().that().resideInAPackage("..pipeline..")
                .should().dependOnClassesThat().resideInAPackage("..aws..")
                .check(production);
    }

    @Test
    void domainDoesNotKnowAboutTheLambdaWiring() {
        noClasses().that().resideInAPackage("..domain..")
                .should().dependOnClassesThat().resideInAnyPackage("..pipeline..", "..s3..")
                .check(production);
    }
}
