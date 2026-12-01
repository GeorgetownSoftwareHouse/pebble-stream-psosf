---
tags: [psosf]
max_turns: 30
timeout_seconds: 900
allowed_tools: [Read, Glob, Grep, Skill, Write, Edit, Bash]
---

Build me a Pebble Stream model for our fund fees. Input: a list of funds with fund ID, fund family, average net assets and an annual fee rate. It should work out each fund's annual fee, total the fees by fund family, and stop the run if any fee rate is above 2%. Include tests, and give me the .psosf file.
