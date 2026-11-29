package com.fams.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.Arrays;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;
import org.springframework.transaction.annotation.Transactional;

final class FamsArchitectureRules {

    static final ArchRule TOP_LEVEL_MODULES_ARE_ACYCLIC = slices()
            .matching("com.fams.(*)..")
            .should()
            .beFreeOfCycles()
            .because("top-level product modules must remain independently changeable");

    static final ArchRule NO_CROSS_MODULE_MAPPER_ACCESS = classes()
            .that()
            .resideInAPackage("com.fams..")
            .should(notAccessMapperInAnotherModule())
            .because("database access is owned by the Mapper's top-level module");

    static final ArchRule CONTROLLERS_ARE_NOT_TRANSACTIONAL = classes()
            .that()
            .haveSimpleNameEndingWith("Controller")
            .should()
            .notBeAnnotatedWith(Transactional.class)
            .because("transactions belong to the application service boundary");

    static final ArchRule CONTROLLER_METHODS_ARE_NOT_TRANSACTIONAL = methods()
            .that()
            .areDeclaredInClassesThat()
            .haveSimpleNameEndingWith("Controller")
            .should()
            .notBeAnnotatedWith(Transactional.class)
            .because("transactions belong to the application service boundary");

    static final ArchRule SERVICES_DO_NOT_DECLARE_CLASS_LEVEL_TRANSACTIONS = classes()
            .that()
            .haveSimpleNameEndingWith("Service")
            .should()
            .notBeAnnotatedWith(Transactional.class)
            .because("a class-level transaction cannot express per-operation read and rollback semantics");

    static final ArchRule APPLICATION_ENTRY_POINT_IS_IN_THE_ROOT_PACKAGE = classes()
            .that()
            .areAnnotatedWith(SpringBootApplication.class)
            .should()
            .resideInAPackage("com.fams")
            .because("root-package placement lets component scanning cover com.fams without an override");

    static final ArchRule SERVICES_DO_NOT_REACH_MYBATIS_MAPPERS = noClasses()
            .that()
            .haveSimpleNameEndingWith("Service")
            .should()
            .dependOnClassesThat()
            .areAnnotatedWith(Mapper.class)
            .because("persistence is owned by the Repository and Port boundary, not the service");

    private static final Pattern SQL_LITERALS_AND_COMMENTS = Pattern.compile(
            "'(?:''|\\\\.|[^'\\\\])*'|\"(?:\"\"|\\\\.|[^\"\\\\])*\"|`(?:``|[^`])*`|--[^\\r\\n]*|/\\*[\\s\\S]*?\\*/");
    private static final Pattern COMPLEX_SQL = Pattern.compile(
            "\\b(?:JOIN|UNION|INTERSECT|EXCEPT|HAVING)\\b|\\bGROUP\\s+BY\\b"
                    + "|\\bOVER\\s*\\(|\\(\\s*SELECT\\b|^\\s*WITH\\b|<\\s*(?:script|if|choose|foreach|where|trim|set)\\b",
            Pattern.CASE_INSENSITIVE);

    static final ArchRule COMPLEX_MYBATIS_SQL_USES_XML = methods()
            .that()
            .areDeclaredInClassesThat().areAnnotatedWith(Mapper.class)
            .should(new ArchCondition<JavaMethod>("keep complex SQL in Mapper XML") {
                @Override
                public void check(JavaMethod method, ConditionEvents events) {
                    var declared = method.reflect();
                    boolean complex = Stream.of(declared.getAnnotationsByType(Select.class),
                                    declared.getAnnotationsByType(Insert.class), declared.getAnnotationsByType(Update.class),
                                    declared.getAnnotationsByType(Delete.class))
                            .flatMap(Arrays::stream)
                            .map(annotation -> switch (annotation) {
                                case Select select -> select.value();
                                case Insert insert -> insert.value();
                                case Update update -> update.value();
                                case Delete delete -> delete.value();
                                default -> throw new IllegalStateException("Unsupported mapper annotation");
                            })
                            .map(parts -> String.join("\n", parts))
                            .map(sql -> SQL_LITERALS_AND_COMMENTS.matcher(sql).replaceAll(" "))
                            .anyMatch(sql -> COMPLEX_SQL.matcher(sql).find());
                    if (complex) {
                        events.add(SimpleConditionEvent.violated(method, method.getFullName()
                                + " declares complex SQL in a MyBatis annotation. Move it to Mapper XML."));
                    }
                }
            });

    static final ArchRule JDBC_QUERIES_USE_NAMED_ROWS_OR_SCALARS = noClasses()
            .should().callMethodWhere(new DescribedPredicate<JavaMethodCall>("return a generic JDBC row map") {
                @Override
                public boolean test(JavaMethodCall call) {
                    var target = call.getTarget();
                    var owner = target.getOwner();
                    if (!owner.isAssignableTo(JdbcOperations.class)
                            && !owner.isAssignableTo(NamedParameterJdbcOperations.class)) {
                        return false;
                    }
                    return "queryForMap".equals(target.getName())
                            || "queryForList".equals(target.getName()) && target.getRawParameterTypes().stream()
                                    .noneMatch(type -> type.isEquivalentTo(Class.class));
                }
            })
            .because("fixed result columns belong in named projections or explicit single-column types");

    static final ArchRule TRANSACTIONAL_METHODS_ARE_PUBLIC = methods()
            .that()
            .areAnnotatedWith(Transactional.class)
            .should()
            .bePublic()
            .because("Spring returns a null transaction attribute for non-public methods before it "
                    + "falls back to the class-level annotation, so a non-public @Transactional never applies");

    private FamsArchitectureRules() {
    }

    private static ArchCondition<JavaClass> notAccessMapperInAnotherModule() {
        return new ArchCondition<>("not access a Mapper in another top-level module") {
            @Override
            public void check(JavaClass source, ConditionEvents events) {
                Optional<String> sourceModule = topLevelModule(source);
                if (sourceModule.isEmpty()) {
                    return;
                }
                for (Dependency dependency : source.getDirectDependenciesFromSelf()) {
                    JavaClass target = dependency.getTargetClass();
                    Optional<String> targetModule = topLevelModule(target);
                    if (
                            target.getSimpleName().endsWith("Mapper")
                                    && targetModule.isPresent()
                                    && !sourceModule.equals(targetModule)
                    ) {
                        events.add(SimpleConditionEvent.violated(
                                source,
                                dependency.getDescription()
                        ));
                    }
                }
            }
        };
    }

    private static Optional<String> topLevelModule(JavaClass type) {
        String packageName = type.getPackageName();
        String prefix = "com.fams.";
        if (!packageName.startsWith(prefix)) {
            return Optional.empty();
        }
        String remainder = packageName.substring(prefix.length());
        int separator = remainder.indexOf('.');
        String module = separator < 0 ? remainder : remainder.substring(0, separator);
        return module.isBlank() ? Optional.empty() : Optional.of(module);
    }
}
