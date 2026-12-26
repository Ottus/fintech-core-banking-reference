package com.fintech.core;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ModularityArchitectureTest {

    private static final JavaClasses MAIN_CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.fintech.core");

    @Test
    void modulithModulesShouldBeValidAndAcyclic() {
        ApplicationModules.of(FintechCoreApplication.class).verify();
    }

    @Test
    void financialModulesMustNotUseFloatOrDoubleFields() {
        fields()
                .that().areDeclaredInClassesThat().resideInAnyPackage(
                        "com.fintech.core.ledger..",
                        "com.fintech.core.wallet..",
                        "com.fintech.core.transfer..",
                        "com.fintech.core.payment..")
                .should().notHaveRawType(float.class)
                .andShould().notHaveRawType(double.class)
                .andShould().notHaveRawType(Float.class)
                .andShould().notHaveRawType(Double.class)
                .allowEmptyShould(true)
                .check(MAIN_CLASSES);
    }

    @Test
    void mustNotUseInsecureJavaUtilRandom() {
        noClasses()
                .should().dependOnClassesThat().haveFullyQualifiedName("java.util.Random")
                .allowEmptyShould(true)
                .check(MAIN_CLASSES);

        noClasses()
                .should().callMethod(Math.class, "random")
                .allowEmptyShould(true)
                .check(MAIN_CLASSES);
    }

    @Test
    void mustNotImportJackson2Databind() {
        noClasses()
                .should().dependOnClassesThat().resideInAPackage("com.fasterxml.jackson.databind..")
                .allowEmptyShould(true)
                .check(MAIN_CLASSES);
    }

    @Test
    void mustNotDependOnOtherModulesInternalPackages() {
        noClasses()
                .that(new DescribedPredicate<>("reside in a com.fintech.core module") {
                    @Override
                    public boolean test(JavaClass javaClass) {
                        return extractModuleName(javaClass.getPackageName()).isPresent();
                    }
                })
                .should(new ArchCondition<>("not depend on another module's internal package") {
                    @Override
                    public void check(JavaClass sourceClass, ConditionEvents events) {
                        String sourceModule = extractModuleName(sourceClass.getPackageName()).orElseThrow();
                        for (Dependency dependency : sourceClass.getDirectDependenciesFromSelf()) {
                            String targetPkg = dependency.getTargetClass().getPackageName();
                            Optional<String> targetModule = extractModuleName(targetPkg);
                            if (targetModule.isPresent()
                                    && !targetModule.get().equals(sourceModule)
                                    && isInternalPackage(targetPkg, targetModule.get())) {
                                events.add(SimpleConditionEvent.violated(
                                        sourceClass,
                                        sourceClass.getName() + " illegally depends on internal class "
                                                + dependency.getTargetClass().getName()));
                            }
                        }
                    }
                })
                .allowEmptyShould(true)
                .check(MAIN_CLASSES);
    }

    @Test
    void pomAndClasspathMustContainZeroH2Dependencies() throws IOException {
        Path pomPath = Path.of("pom.xml");
        assertThat(pomPath).exists();
        String pomContent = Files.readString(pomPath).toLowerCase(Locale.ROOT);
        assertThat(pomContent)
                .doesNotContain("h2database")
                .doesNotContain("<artifactid>h2</artifactid>");

        assertThatThrownBy(() -> Class.forName("org.h2.Driver"))
                .isInstanceOf(ClassNotFoundException.class);
    }

    private static Optional<String> extractModuleName(String packageName) {
        String prefix = "com.fintech.core.";
        if (!packageName.startsWith(prefix)) {
            return Optional.empty();
        }
        String remainder = packageName.substring(prefix.length());
        if (remainder.isBlank()) {
            return Optional.empty();
        }
        int dot = remainder.indexOf('.');
        return Optional.of(dot < 0 ? remainder : remainder.substring(0, dot));
    }

    private static boolean isInternalPackage(String packageName, String moduleName) {
        String internalPrefix = "com.fintech.core." + moduleName + ".internal";
        return packageName.equals(internalPrefix) || packageName.startsWith(internalPrefix + ".");
    }
}
