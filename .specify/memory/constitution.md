# Commerce Constitution

> A small e-commerce application that teaches Domain Driven Design, event sourcing and lightweight CQRS. Clarity matters more than features, and every design choice should be easy to see in the code.

This file says how work in `specs/` is chosen, done and finished, whether by the Ralph loop or in a normal session. The project's own rules aren't here: they're in `CLAUDE.md`, starting with its base prompt, and in the `CLAUDE.md` and skills for the area being changed. Read them before changing anything, every time, since a loop run starts with nothing in its context.

## Context detection

**Ralph loop mode.** You were started by `scripts/ralph-loop.sh`, whose prompt says so. There's no one to ask. In build mode, work through one step, as [One run of the loop](#one-run-of-the-loop) says. In plan mode, write specs' steps, as [Planning specs](#planning-specs) says. Either way, end with a signal.

**Interactive mode.** Anything else. The user is there, so ask when something needs a decision, and write specs with them. Only take on a spec the user asks for, whatever its status.

## Specs

A spec is one piece of work to build, in `specs/NNN-name.md`. `NNN` is its number, from the same sequence as the items in `PLAN.md`, so `#181` means the same thing in either place and numbers are never reused. The next free number is kept in `PLAN.md`. Known gaps and what's out of scope stay in `PLAN.md`: a gap becomes a spec, keeping its number, when the user wants it fixed, and links to it in `README.md` and `docs/` then point to the spec.

| Status | Meaning | What the loop does |
|---|---|---|
| **Proposed** | An idea that hasn't been agreed | Nothing |
| **Planned** | The direction is decided, but no one has asked for it yet | Nothing |
| **Queued** | The user has asked for it to be built | Starts it, lowest number first |
| **In progress** | Some steps are done | Carries on with it, before anything queued |
| **Waiting** | Stopped on a question for the user | Nothing, until the user answers and queues it again |

Only the user moves a spec to **Queued**. Before they do, it needs acceptance criteria that a test or a reading of the code can show are met, and a checklist of steps each small enough for one run. The steps can be written with the user in a session, or by plan mode for the user to review.

Each spec has these sections:

- A heading, `# #NNN. Title`, and under it `**Status:** <status> · <area>`.
- **Overview.** What happens now, why it matters, and the direction for the change.
- **Acceptance criteria.** A checklist of what must be true when it's done.
- **Steps.** A checklist, in order. A step marked *(by hand)* is for the user, or happens in another repo.
- **Decisions**, if any, each dated: *2026-12-15: try the swap with a temporary `includeBuild`*.
- **Questions**, if any, which the loop adds when it can't go on.

## One run of the loop

1. Read `CLAUDE.md`, then the spec: the first spec **In progress**, or else the lowest-numbered one **Queued**. If there's neither, output `<promise>ALL_DONE</promise>` and stop.
2. Read the documents the spec links to, and the `CLAUDE.md` or skill for each area the step touches.
3. Take the first unticked step. If it's *(by hand)*, or needs a decision that the spec's Decisions don't make, go to [Stopping on a question](#stopping-on-a-question).
4. Do that one step, and only that step. A step's change includes its tests and its KDoc, and the docs it changes.
5. Run the checks: `./gradlew check testCodeCoverageVerification`, then `./gradlew :dokkaGenerate` if KDoc changed, and `./gradlew integrationTest` if the step changes how the parts work together. Fix whatever fails, and run them again. If a failure has nothing to do with the step, such as Docker not running, stop on a question rather than working around it.
6. Tick the step, and set the status to **In progress**. If it was the last step, check each acceptance criterion against the code. Tick the ones that are met, and add a step for any that isn't. When every criterion is met, finish the spec: make sure `README.md` and `docs/` describe what now exists, then delete the spec file, since the docs describe the result and git keeps the history. Repoint any links to it in `README.md` and `docs/`.
7. Commit everything with a message in the project's style, which `CLAUDE.md` gives: `Add typed IDs`, not `feat: add typed IDs.`. Don't push.
8. Output `<promise>DONE</promise>`.

Never output a signal you haven't earned. A run that ends without one is retried, which is better than one that claims a step it didn't finish.

### Stopping on a question

Add the question under the spec's **Questions**, saying what you found and the options you see, with the one you'd choose. Set the status to **Waiting**, commit the spec on its own, and output `<promise>DONE</promise>`. The next run then moves on to the next spec.

## Planning specs

Plan mode is one run that writes steps without building anything. It plans the spec its prompt names, or else every spec **Planned**, **Queued** or **In progress**, and never changes a spec's status, since only the user queues one.

For each spec:

1. Read `CLAUDE.md`, the spec, the documents it links to, and the code it would change. Find what already exists and what's missing: the classes and tests each change touches, the docs that describe them, and anything the spec assumes that isn't so.
2. Write its **Steps** as a checklist, in the order they can be built, each small enough for one run of the loop, and each leaving `./gradlew check` passing. Name the files and classes a step changes. A step includes its own tests and KDoc, and the last steps update `README.md` and `docs/`. Keep the steps the user wrote, rewording or splitting one only where the code shows it's wrong or too big, and keep every *(by hand)* step. Tick a step that the code shows is already done. Leave ticked steps alone.
3. If it has no **Acceptance criteria**, write some, and add a question asking the user to confirm them.
4. Under **Questions**, list anything the code doesn't settle and the Decisions don't make, with the options and the one you'd choose. Don't decide it yourself.

Change nothing outside `specs/`: the script stops if a plan's commit does. Commit the specs as `Plan #181`, or `Plan the specs` for several, and output `<promise>DONE</promise>`. If there's no spec to plan, output `<promise>ALL_DONE</promise>`.

### Finding something else

Anything you find but don't fix goes in `PLAN.md` as a new item with the next free number, as its "How to work from this file" says. Don't fix it in this run.

## Autonomy

YOLO Mode: DISABLED
Git Autonomy: commit, never push

`scripts/ralph-loop.sh` gives each run the permissions in `.specify/loop-settings.json`: Gradle, npm, reading the repo, editing files in it, and `git add` and `git commit`. Anything else is refused, and the run should stop on a question rather than look for another way. In particular, never start the app or send a request to a server: the checks start every server they need, and the user may have their own running.

## Decisions

- *2026-12-15: specs move from `PLAN.md` into `specs/`, keeping their numbers. Known gaps and what's out of scope stay in `PLAN.md`.*
- *2026-12-15: the loop commits each step on the branch it runs on and never pushes. It refuses to run on `main`.*
- *2026-12-15: runs get an allowlist of permissions, rather than skipping them.*
- *2026-12-15: this file holds only the workflow for specs. The project's rules stay in `CLAUDE.md`.*
- *2026-12-15: plan mode writes each spec's own steps, rather than a separate `IMPLEMENTATION_PLAN.md` as Ralph's does, so there's one list of steps for each spec.*
