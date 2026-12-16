"use strict";

const SHORT_ID = /^[A-Z0-9]{4,32}$/;
const GROUP_ID = /^[A-Z0-9-]{4,64}$/;

function isGroupId(value) {
  return typeof value === "string" && GROUP_ID.test(value);
}

function normalizedGroup(data, adminId) {
  if (!data || typeof data !== "object" || Array.isArray(data) ||
      Object.keys(data).some((key) => !["groupId", "name", "members"].includes(key))) {
    throw new Error("Invalid group payload");
  }
  const groupId = data && data.groupId;
  const name = data && data.name;
  const members = data && data.members;
  if (!isGroupId(groupId)) {
    throw new Error("Invalid groupId");
  }
  if (typeof name !== "string" || name.length === 0 || name.length > 128 || name.trim() !== name) {
    throw new Error("Invalid group name");
  }
  if (!Array.isArray(members) || members.length === 0 || members.length > 100 ||
      members.some((member) => typeof member !== "string" || !SHORT_ID.test(member)) ||
      new Set(members).size !== members.length || !members.includes(adminId)) {
    throw new Error("Invalid group members");
  }
  return {groupId, name, members: [...members], adminId};
}

function groupLeavePlan(data, localId) {
  const adminId = data && data.adminId;
  const members = data && data.members;
  if (!SHORT_ID.test(adminId || "") || !Array.isArray(members) ||
      members.some((member) => typeof member !== "string" || !SHORT_ID.test(member)) ||
      new Set(members).size !== members.length || !members.includes(adminId)) {
    throw new Error("Invalid group membership");
  }
  if (adminId === localId) throw new Error("Group admin must delete the group");
  if (!members.includes(localId)) return {members: [...members], changed: false};
  return {members: members.filter((member) => member !== localId), changed: true};
}

function groupMembershipResult(exists, data, localId) {
  if (!exists) return {exists: false, member: false};
  const members = data && data.members;
  if (!Array.isArray(members) || members.some((member) => typeof member !== "string")) {
    return {exists: true, member: null};
  }
  return {exists: true, member: members.includes(localId)};
}

module.exports = {groupLeavePlan, groupMembershipResult, isGroupId, normalizedGroup};
