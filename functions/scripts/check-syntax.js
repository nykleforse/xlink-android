"use strict";

const {readdirSync} = require("node:fs");
const {join} = require("node:path");
const {spawnSync} = require("node:child_process");

let checked = 0;

function checkDirectory(directory) {
  for (const entry of readdirSync(directory, {withFileTypes: true})) {
    const path = join(directory, entry.name);
    if (entry.isDirectory() && entry.name !== "node_modules" && !entry.name.startsWith(".")) {
      checkDirectory(path);
    } else if (entry.isFile() && entry.name.endsWith(".js")) {
      const result = spawnSync(process.execPath, ["--check", path], {stdio: "inherit"});
      if (result.error) throw result.error;
      if (result.status !== 0) process.exit(result.status || 1);
      checked++;
    }
  }
}

checkDirectory(join(__dirname, ".."));
console.log(`Checked ${checked} JavaScript files (syntax only).`);
