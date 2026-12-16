"use strict";

const assert = require("node:assert/strict");
const {copyFileSync, mkdirSync, mkdtempSync, rmSync, writeFileSync} = require("node:fs");
const {tmpdir} = require("node:os");
const {dirname, join} = require("node:path");
const {spawnSync} = require("node:child_process");
const {test} = require("node:test");

function checkFixture(t, files) {
  const root = mkdtempSync(join(tmpdir(), "xlink-syntax-"));
  t.after(() => rmSync(root, {recursive: true, force: true}));
  mkdirSync(join(root, "scripts"));
  copyFileSync(join(__dirname, "../scripts/check-syntax.js"), join(root, "scripts/check-syntax.js"));
  for (const [name, contents] of Object.entries(files)) {
    const target = join(root, name);
    mkdirSync(dirname(target), {recursive: true});
    writeFileSync(target, contents);
  }
  return spawnSync(process.execPath, [join(root, "scripts/check-syntax.js")], {
    cwd: tmpdir(), encoding: "utf8",
  });
}

test("syntax check parses local JavaScript without executing it or visiting dependencies", (t) => {
  const result = checkFixture(t, {
    "index.js": "throw new Error('must not execute');",
    "scripts/helper with spaces.js": "module.exports = 1;",
    "test/nested/example.js": "const value = 1;",
    "node_modules/broken/index.js": "const = ;",
    ".cache/broken.js": "const = ;",
  });
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /Checked 4 JavaScript files/);
});

for (const name of ["helper.js", "scripts/helper.js", "test/nested/helper.js"]) {
  test(`syntax check fails for invalid ${name}`, (t) => {
    const result = checkFixture(t, {[name]: "const = ;"});
    assert.notEqual(result.status, 0);
    assert.match(result.stderr, /SyntaxError/);
  });
}
