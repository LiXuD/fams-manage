package com.fams.auth;

import java.time.Instant;
import java.util.List;

import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
interface AccountAdminMapper {

    @Select("SELECT COUNT(*) FROM fams_system_account")
    long countAccounts();

    List<SystemAccountAdminRow> listAccounts(
            @Param("offset") int offset,
            @Param("limit") int limit);

    SystemAccountAdminRow findAccount(long accountId);

    @Select("SELECT id, status, version FROM fams_employee WHERE id = #{employeeId}")
    @ConstructorArgs({
        @Arg(column = "id", javaType = long.class, id = true),
        @Arg(column = "status", javaType = String.class),
        @Arg(column = "version", javaType = long.class)
    })
    EmployeeAdminRow findEmployee(long employeeId);

    @Select("SELECT COUNT(*) FROM fams_system_account WHERE username_normalized = #{username}")
    int countByNormalizedUsername(String username);

    @Select("SELECT COUNT(*) FROM fams_system_account WHERE employee_id = #{employeeId}")
    int countByEmployeeId(long employeeId);

    @Insert("""
            INSERT INTO fams_system_account
                (employee_id, username, username_normalized, password_hash, status,
                 initial_password_required, failed_attempts, auth_epoch, authorization_version,
                 version, created_at, updated_at, created_by, updated_by)
            VALUES
                (#{employeeId}, #{username}, #{normalizedUsername}, #{passwordHash}, 'ENABLED',
                 TRUE, 0, 0, 0, 0, #{now}, #{now}, #{actorAccountId}, #{actorAccountId})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertAccount(NewSystemAccountRow account);

    @Update("""
            UPDATE fams_system_account
            SET status = #{status}, failed_attempts = 0, locked_until = NULL,
                auth_epoch = auth_epoch + 1, version = version + 1,
                updated_at = #{now}, updated_by = #{actorAccountId}
            WHERE id = #{accountId} AND version = #{expectedVersion}
            """)
    int updateStatus(
            @Param("accountId") long accountId,
            @Param("expectedVersion") long expectedVersion,
            @Param("status") AccountStatus status,
            @Param("actorAccountId") long actorAccountId,
            @Param("now") Instant now);

    @Update("""
            UPDATE fams_system_account
            SET password_hash = #{passwordHash}, initial_password_required = TRUE,
                failed_attempts = 0, locked_until = NULL, auth_epoch = auth_epoch + 1,
                version = version + 1, updated_at = #{now}, updated_by = #{actorAccountId}
            WHERE id = #{accountId} AND version = #{expectedVersion}
            """)
    int resetInitialPassword(
            @Param("accountId") long accountId,
            @Param("expectedVersion") long expectedVersion,
            @Param("passwordHash") String passwordHash,
            @Param("actorAccountId") long actorAccountId,
            @Param("now") Instant now);

    @Select("""
            SELECT COUNT(*) FROM fams_account_role
            WHERE account_id = #{accountId} AND role_code = #{role}
            """)
    int countRole(@Param("accountId") long accountId, @Param("role") Role role);

    @Insert("""
            INSERT INTO fams_account_role (account_id, role_code, granted_at, granted_by)
            VALUES (#{accountId}, #{role}, #{now}, #{actorAccountId})
            """)
    int insertRole(
            @Param("accountId") long accountId,
            @Param("role") Role role,
            @Param("actorAccountId") long actorAccountId,
            @Param("now") Instant now);

    @Update("""
            DELETE FROM fams_account_role
            WHERE account_id = #{accountId} AND role_code = #{role}
            """)
    int deleteRole(@Param("accountId") long accountId, @Param("role") Role role);

    @Update("""
            UPDATE fams_system_account
            SET auth_epoch = auth_epoch + 1,
                authorization_version = authorization_version + 1,
                version = version + 1, updated_at = #{now}, updated_by = #{actorAccountId}
            WHERE id = #{accountId} AND version = #{expectedVersion}
            """)
    int advanceRoleVersion(
            @Param("accountId") long accountId,
            @Param("expectedVersion") long expectedVersion,
            @Param("actorAccountId") long actorAccountId,
            @Param("now") Instant now);

    @Select("""
            SELECT payload_sha256, http_status, response_body_json, resource_id, resource_version
            FROM fams_idempotency_record
            WHERE actor_account_id = #{actorAccountId}
              AND operation_id = #{operationId}
              AND idempotency_key = #{idempotencyKey}
              AND expires_at > UTC_TIMESTAMP(3)
            """)
    @ConstructorArgs({
        @Arg(column = "payload_sha256", javaType = String.class),
        @Arg(column = "http_status", javaType = int.class),
        @Arg(column = "response_body_json", javaType = String.class),
        @Arg(column = "resource_id", javaType = Long.class),
        @Arg(column = "resource_version", javaType = Long.class)
    })
    AdminIdempotencyRow findIdempotency(
            @Param("actorAccountId") long actorAccountId,
            @Param("operationId") String operationId,
            @Param("idempotencyKey") String idempotencyKey);

    @Insert("""
            INSERT INTO fams_idempotency_record
                (actor_account_id, operation_id, idempotency_key, payload_sha256,
                 result_status, http_status, response_body_json, resource_type,
                 resource_id, resource_version, created_at, completed_at, expires_at)
            VALUES
                (#{actorAccountId}, #{operationId}, #{idempotencyKey}, #{payloadFingerprint},
                 'SUCCEEDED', #{httpStatus}, #{responseBodyJson}, 'SYSTEM_ACCOUNT',
                 #{resourceId}, #{resourceVersion}, #{now}, #{now}, #{expiresAt})
            """)
    int insertIdempotency(
            @Param("actorAccountId") long actorAccountId,
            @Param("operationId") String operationId,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("payloadFingerprint") String payloadFingerprint,
            @Param("httpStatus") int httpStatus,
            @Param("responseBodyJson") String responseBodyJson,
            @Param("resourceId") Long resourceId,
            @Param("resourceVersion") Long resourceVersion,
            @Param("now") Instant now,
            @Param("expiresAt") Instant expiresAt);

    AuthorizationAdminRow findCurrentAuthorization(
            @Param("accountId") long accountId,
            @Param("role") Role role);

    List<AuthorizationScopeRow> findScopes(long authorizationId);

    List<VersionedReferenceRow> findOrganizationReferences(long scopeId);

    List<VersionedReferenceRow> findWarehouseReferences(long scopeId);

    @Select("""
            SELECT permission_code
            FROM fams_account_field_permission
            WHERE authorization_id = #{authorizationId}
            ORDER BY permission_code
            """)
    List<String> findFieldPermissions(long authorizationId);

    List<AuthorizationAdminRow> findActiveAuthorizations(long accountId);

    @Select("""
            SELECT COUNT(*) FROM fams_organization
            WHERE id = #{referenceId} AND version = #{version} AND status = 'ACTIVE'
            """)
    int countCurrentOrganization(
            @Param("referenceId") long referenceId,
            @Param("version") long version);

    @Select("""
            SELECT COUNT(*) FROM fams_warehouse
            WHERE id = #{referenceId} AND version = #{version} AND status = 'ACTIVE'
            """)
    int countCurrentWarehouse(
            @Param("referenceId") long referenceId,
            @Param("version") long version);

    @Update("""
            UPDATE fams_account_authorization
            SET superseded_at = #{now}
            WHERE id = #{authorizationId} AND superseded_at IS NULL
            """)
    int supersedeAuthorization(
            @Param("authorizationId") long authorizationId,
            @Param("now") Instant now);

    @Insert("""
            INSERT INTO fams_account_authorization
                (account_id, role_code, generation_no, authorization_status,
                 predecessor_authorization_id, changed_by, change_reason, created_at)
            VALUES
                (#{accountId}, #{role}, #{generation}, #{status},
                 #{predecessorId}, #{actorAccountId}, #{reason}, #{now})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertAuthorization(NewAuthorizationRow authorization);

    @Insert("""
            INSERT INTO fams_account_data_scope (authorization_id, scope_type)
            VALUES (#{authorizationId}, #{scopeType})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertDataScope(NewDataScopeRow scope);

    @Insert("""
            INSERT INTO fams_account_scope_organization
                (data_scope_id, organization_id, organization_version_at_grant)
            VALUES (#{scopeId}, #{referenceId}, #{version})
            """)
    int insertOrganizationReference(
            @Param("scopeId") long scopeId,
            @Param("referenceId") long referenceId,
            @Param("version") long version);

    @Insert("""
            INSERT INTO fams_account_scope_warehouse
                (data_scope_id, warehouse_id, warehouse_version_at_grant)
            VALUES (#{scopeId}, #{referenceId}, #{version})
            """)
    int insertWarehouseReference(
            @Param("scopeId") long scopeId,
            @Param("referenceId") long referenceId,
            @Param("version") long version);

    @Insert("""
            INSERT INTO fams_account_field_permission
                (authorization_id, permission_code, granted_at)
            VALUES (#{authorizationId}, #{permissionCode}, #{now})
            """)
    int insertFieldPermission(
            @Param("authorizationId") long authorizationId,
            @Param("permissionCode") String permissionCode,
            @Param("now") Instant now);

    @Update("""
            UPDATE fams_system_account
            SET auth_epoch = auth_epoch + 1,
                authorization_version = authorization_version + 1,
                updated_at = #{now}, updated_by = #{actorAccountId}
            WHERE id = #{accountId}
            """)
    int advanceAuthorizationEpoch(
            @Param("accountId") long accountId,
            @Param("actorAccountId") long actorAccountId,
            @Param("now") Instant now);
}
