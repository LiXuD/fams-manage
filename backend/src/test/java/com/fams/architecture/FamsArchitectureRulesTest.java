package com.fams.architecture;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.util.Map;

class FamsArchitectureRulesTest {

    private final JavaClasses violatingFixtures = new ClassFileImporter()
            .importPackages("com.fams.modulea.fixture", "com.fams.moduleb.fixture");

    @Test
    void cycleRuleRejectsAnIntentionalModuleCycle() {
        assertThrows(
                AssertionError.class,
                () -> FamsArchitectureRules.TOP_LEVEL_MODULES_ARE_ACYCLIC.check(
                        violatingFixtures
                )
        );
    }

    @Test
    void mapperRuleRejectsIntentionalCrossModuleAccess() {
        assertThrows(
                AssertionError.class,
                () -> FamsArchitectureRules.NO_CROSS_MODULE_MAPPER_ACCESS.check(
                        violatingFixtures
                )
        );
    }

    @Test
    void transactionRulesRejectIntentionalControllerTransactions() {
        assertThrows(
                AssertionError.class,
                () -> FamsArchitectureRules.CONTROLLERS_ARE_NOT_TRANSACTIONAL.check(
                        violatingFixtures
                )
        );
        assertThrows(
                AssertionError.class,
                () -> FamsArchitectureRules.CONTROLLER_METHODS_ARE_NOT_TRANSACTIONAL.check(
                        violatingFixtures
                )
        );
    }

    @Test
    void jdbcRuleRejectsMapOverloadsOnBothJdbcApis() {
        var fixtures = new ClassFileImporter().importClasses(MapQueries.class);
        var failure = assertThrows(AssertionError.class,
                () -> FamsArchitectureRules.JDBC_QUERIES_USE_NAMED_ROWS_OR_SCALARS.check(fixtures));
        assertTrue(failure.getMessage().contains("queryForMap"), failure.getMessage());
        assertTrue(failure.getMessage().contains("queryForList"), failure.getMessage());
    }

    @Test
    void jdbcRuleAllowsExplicitScalarTypesAndRowMappers() {
        var fixtures = new ClassFileImporter().importClasses(TypedQueries.class);
        assertDoesNotThrow(() -> FamsArchitectureRules.JDBC_QUERIES_USE_NAMED_ROWS_OR_SCALARS.check(fixtures));
    }

    @Test
    void myBatisRuleRejectsJoinsAndDynamicScriptsInAnnotations() {
        var fixtures = new ClassFileImporter().importClasses(ComplexAnnotationMapper.class);
        var failure = assertThrows(AssertionError.class,
                () -> FamsArchitectureRules.COMPLEX_MYBATIS_SQL_USES_XML.check(fixtures));
        assertTrue(failure.getMessage().contains("joinedRows"), failure.getMessage());
        assertTrue(failure.getMessage().contains("updateIfPresent"), failure.getMessage());
    }

    @Test
    void myBatisRuleAllowsSimpleSqlAndIgnoresKeywordsInLiterals() {
        var fixtures = new ClassFileImporter().importClasses(SimpleAnnotationMapper.class);
        assertDoesNotThrow(() -> FamsArchitectureRules.COMPLEX_MYBATIS_SQL_USES_XML.check(fixtures));
    }

    @Mapper
    private interface ComplexAnnotationMapper {
        @Select({"SELECT e.id FROM example e", "JOIN labels l ON l.example_id = e.id"})
        long joinedRows();

        @Update({"<script>", "UPDATE example SET value = #{value} WHERE id = #{id}", "</script>"})
        int updateIfPresent(long id, String value);
    }

    @Mapper
    private interface SimpleAnnotationMapper {
        @Select("SELECT id FROM example WHERE description = 'join two words' AND id = #{id}")
        long byId(long id);
    }

    private static class MapQueries {
        void read(JdbcOperations jdbc, NamedParameterJdbcTemplate named) {
            jdbc.queryForMap("SELECT id FROM example");
            named.queryForList("SELECT id FROM example", Map.of());
        }
    }

    private static class TypedQueries {
        void read(JdbcTemplate jdbc, NamedParameterJdbcTemplate named) {
            jdbc.queryForList("SELECT document FROM example", byte[].class);
            named.queryForList("SELECT id FROM example", Map.of(), Long.class);
            jdbc.query("SELECT id FROM example", (row, index) -> row.getLong("id"));
        }
    }
}
