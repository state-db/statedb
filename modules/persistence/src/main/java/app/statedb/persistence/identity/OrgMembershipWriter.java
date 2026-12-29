package app.statedb.persistence.identity;

import app.statedb.persistence.RequestValidationException;
import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditLog;
import app.statedb.persistence.audit.AuditTarget;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import java.time.Instant;
import java.util.UUID;

@ApplicationScoped
public class OrgMembershipWriter {

  @Inject AuditLog audit;

  @Transactional
  public MembershipResult add(UUID orgId, UUID userId, OrgMember.Role role) {
    lockOrg(orgId);
    requireHuman(role);
    User user = User.findById(userId);
    if (user == null) throw new RequestValidationException("user does not exist");
    if (ServiceAccountCreator.SERVICE_ISS.equals(user.iss)) {
      throw new RequestValidationException(
          "service accounts cannot be added as organization members");
    }
    if (user.deactivatedAt != null) {
      throw new RequestValidationException(
          "deactivated users cannot be added as organization members");
    }
    if (OrgMember.findById(new OrgMember.PK(orgId, userId)) != null) {
      throw new RequestValidationException("user is already a member");
    }
    OrgMember member = new OrgMember();
    member.orgId = orgId;
    member.userId = userId;
    member.role = role;
    member.persistAndFlush();
    audit.record(AuditAction.MEMBER_ADD, target(orgId, user), AuditDetail.of("role", role.name()));
    return result(member, user);
  }

  @Transactional
  public MembershipResult changeRole(UUID orgId, UUID userId, OrgMember.Role role) {
    lockOrg(orgId);
    requireHuman(role);
    OrgMember member = humanMember(orgId, userId);
    if (member.role == OrgMember.Role.owner && role != OrgMember.Role.owner)
      requireAnotherOwner(orgId);
    User user = User.findById(userId);
    if (member.role != role) {
      audit.record(
          AuditAction.MEMBER_ROLE_CHANGE,
          target(orgId, user),
          AuditDetail.of("from", member.role.name(), "to", role.name()));
    }
    member.role = role;
    member.persistAndFlush();
    return result(member, user);
  }

  @Transactional
  public void remove(UUID orgId, UUID userId) {
    lockOrg(orgId);
    OrgMember member = humanMember(orgId, userId);
    if (member.role == OrgMember.Role.owner) requireAnotherOwner(orgId);
    member.delete();
    audit.record(
        AuditAction.MEMBER_REMOVE,
        target(orgId, User.findById(userId)),
        AuditDetail.of("role", member.role.name()));
  }

  private static AuditTarget target(UUID orgId, User user) {
    return AuditTarget.member(orgId, user.id, user.email != null ? user.email : user.displayName);
  }

  private static OrgMember humanMember(UUID orgId, UUID userId) {
    OrgMember member = OrgMember.findById(new OrgMember.PK(orgId, userId));
    if (member == null || member.role == OrgMember.Role.service) {
      throw new jakarta.ws.rs.NotFoundException();
    }
    return member;
  }

  private static void requireAnotherOwner(UUID orgId) {
    if (OrgMember.count("orgId = ?1 and role = ?2", orgId, OrgMember.Role.owner) <= 1) {
      throw new LastOwnerException();
    }
  }

  private static void requireHuman(OrgMember.Role role) {
    if (role == null || !OrgMember.Role.humanRoles().contains(role)) {
      throw new RequestValidationException("role must be owner, member, viewer, or guest");
    }
  }

  private static void lockOrg(UUID orgId) {
    if (Organization.findById(orgId, LockModeType.PESSIMISTIC_WRITE) == null) {
      throw new jakarta.ws.rs.NotFoundException();
    }
  }

  private static MembershipResult result(OrgMember member, User user) {
    return new MembershipResult(
        member.orgId, user.id, user.email, user.displayName, member.role, member.createdAt);
  }

  public record MembershipResult(
      UUID orgId,
      UUID userId,
      String email,
      String displayName,
      OrgMember.Role role,
      Instant joinedAt) {}
}
