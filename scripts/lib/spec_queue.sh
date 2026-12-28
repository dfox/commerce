#!/bin/bash
#
# Finds the spec the Ralph loop works on next, from each spec's status line,
# as .specify/memory/constitution.md describes. Adapted from
# https://github.com/fstandhartinger/ralph-wiggum (MIT).

# Prints each spec in the directory whose status line has the given status, in number order.
specs_with_status() {
    local status="$1"
    local specs_dir="${2:-specs}"

    [ -d "$specs_dir" ] || return 0
    find "$specs_dir" -maxdepth 1 -type f -name '[0-9]*.md' | sort | while IFS= read -r spec_file; do
        if grep -Eq "^\*\*Status:\*\* ${status}( |$)" "$spec_file"; then
            printf '%s\n' "$spec_file"
        fi
    done
}

# Prints each spec that plan mode writes the steps of: those planned, queued or in progress.
specs_to_plan() {
    local specs_dir="${1:-specs}"

    {
        specs_with_status "Planned" "$specs_dir"
        specs_with_status "Queued" "$specs_dir"
        specs_with_status "In progress" "$specs_dir"
    } | sort
}

# Prints the spec to work on next: the first one in progress, or else the first one queued.
# Prints nothing when there's no work for the loop.
next_spec() {
    local specs_dir="${1:-specs}"
    local spec

    spec=$(specs_with_status "In progress" "$specs_dir" | head -n 1)
    if [ -z "$spec" ]; then
        spec=$(specs_with_status "Queued" "$specs_dir" | head -n 1)
    fi
    printf '%s' "$spec"
}
