import argparse
import os
import re
import subprocess
import sys
from collections import deque

GLOBAL_TRIGGER_FILES = {
    "build.gradle",
    "common.gradle",
    "gradle.properties",
    "mockitoAgent.gradle",
    "playFlavor.gradle",
    "settings.gradle",
}

GLOBAL_TRIGGER_PREFIXES = (
    "config/",
    "gradle/",
)


def parse_modules():
    with open("settings.gradle", encoding="utf-8") as f:
        modules = re.findall(r"include\s+['\"](:[^'\"]+)['\"]", f.read())

    info = {}
    reverse_deps = {m: set() for m in modules}

    for mod in modules:
        mod_dir = mod.lstrip(":").replace(":", "/")
        build_gradle = os.path.join(mod_dir, "build.gradle")
        content = ""
        if os.path.isfile(build_gradle):
            with open(build_gradle, encoding="utf-8") as f:
                content = f.read()

        has_play = "playFlavor.gradle" in content
        has_ktlint = "ktlint" in content
        has_test = has_source_files(os.path.join(mod_dir, "src", "test"), (".java", ".kt"))
        has_java = any(
            has_source_files(os.path.join(mod_dir, "src", flavor, "java"), (".java",))
            for flavor in ("main", "play", "free")
        )
        deps = set(re.findall(r"project\(['\"](:[^'\"]+)['\"]\)", content))

        info[mod] = {
            "dir": mod_dir,
            "has_play": has_play,
            "has_ktlint": has_ktlint,
            "has_test": has_test,
            "has_java": has_java,
            "deps": deps,
        }
        for dep in deps:
            if dep in reverse_deps:
                reverse_deps[dep].add(mod)

    return info, reverse_deps


def has_source_files(root_dir, extensions):
    if not os.path.isdir(root_dir):
        return False
    for _, _, files in os.walk(root_dir):
        if any(name.endswith(extensions) for name in files):
            return True
    return False


def all_layout_files():
    layouts = []
    for root, _, files in os.walk("."):
        norm = root.replace("\\", "/")
        if norm.endswith("/res/layout"):
            for name in sorted(files):
                if name.endswith(".xml"):
                    layouts.append(os.path.join(norm[2:] if norm.startswith("./") else norm, name))
    return sorted(layouts)


def get_changed_files(base_ref):
    merge_base = subprocess.check_output(
        ["git", "merge-base", base_ref, "HEAD"],
        text=True,
    ).strip()
    output = subprocess.check_output(
        ["git", "diff", "--name-only", f"{merge_base}...HEAD"],
        text=True,
    )
    return [line.strip() for line in output.splitlines() if line.strip()]


def find_module_for_file(path, dir_to_mod):
    best_mod = None
    best_len = -1
    for mod_dir, mod in dir_to_mod.items():
        prefix = mod_dir + "/"
        if path.startswith(prefix) and len(mod_dir) > best_len:
            best_mod = mod
            best_len = len(mod_dir)
    return best_mod


def compute_plan(base_ref):
    info, reverse_deps = parse_modules()
    dir_to_mod = {data["dir"]: mod for mod, data in info.items()}

    full_run = not base_ref
    changed_files = []
    if base_ref:
        try:
            changed_files = get_changed_files(base_ref)
        except subprocess.CalledProcessError:
            full_run = True

    if not full_run:
        for path in changed_files:
            if path in GLOBAL_TRIGGER_FILES or path.startswith(GLOBAL_TRIGGER_PREFIXES):
                full_run = True
                break

    tasks = []
    if full_run:
        direct_mods = sorted(info.keys())
        affected_mods = direct_mods
        layouts = all_layout_files()

        tasks.append("checkstyle")
        tasks.append(":app:lintFreeDebug")
        tasks.append(":app-wearos:lintFreeDebug")
        tasks.append(":app-wearos:ktlintCheck")
        for mod in direct_mods:
            tasks.append(f"{mod}:spotbugsPlayDebug" if info[mod]["has_play"] else f"{mod}:spotbugsDebug")
        for mod in affected_mods:
            if info[mod]["has_test"]:
                tasks.append(
                    f"{mod}:testPlayDebugUnitTest" if info[mod]["has_play"] else f"{mod}:testDebugUnitTest"
                )
    else:
        direct_set = set()
        layouts = []
        for path in changed_files:
            mod = find_module_for_file(path, dir_to_mod)
            if mod:
                direct_set.add(mod)
            if "/res/layout/" in path and path.endswith(".xml") and os.path.isfile(path):
                layouts.append(path)

        affected_set = set(direct_set)
        queue = deque(direct_set)
        while queue:
            current = queue.popleft()
            for dependent in reverse_deps.get(current, ()):
                if dependent not in affected_set:
                    affected_set.add(dependent)
                    queue.append(dependent)

        direct_mods = sorted(direct_set)
        affected_mods = sorted(affected_set)
        layouts = sorted(set(layouts))

        for mod in direct_mods:
            data = info[mod]
            if data["has_java"]:
                tasks.append(f"{mod}:checkstyle")
            if data["has_ktlint"]:
                tasks.append(f"{mod}:ktlintCheck")
            tasks.append(f"{mod}:spotbugsPlayDebug" if data["has_play"] else f"{mod}:spotbugsDebug")
            tasks.append(f"{mod}:lintFreeDebug" if data["has_play"] else f"{mod}:lintDebug")

        for mod in affected_mods:
            data = info[mod]
            if data["has_test"]:
                tasks.append(
                    f"{mod}:testPlayDebugUnitTest" if data["has_play"] else f"{mod}:testDebugUnitTest"
                )

    return {
        "full_run": full_run,
        "direct_mods": direct_mods,
        "affected_mods": affected_mods,
        "tasks": tasks,
        "layouts": layouts,
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", default="")
    parser.add_argument("--mode", choices=("tasks", "layouts", "summary"), required=True)
    args = parser.parse_args()

    plan = compute_plan(args.base.strip())

    if args.mode == "tasks":
        print(" ".join(plan["tasks"]))
    elif args.mode == "layouts":
        for path in plan["layouts"]:
            print(path)
    elif args.mode == "summary":
        scope = "full" if plan["full_run"] else "affected"
        print(f"Scope: {scope}")
        print(f"Direct modules ({len(plan['direct_mods'])}): {', '.join(plan['direct_mods']) or 'none'}")
        print(f"Affected modules ({len(plan['affected_mods'])}): {', '.join(plan['affected_mods']) or 'none'}")
        print(f"Layout XML files ({len(plan['layouts'])})")
        print(f"Gradle tasks ({len(plan['tasks'])}): {' '.join(plan['tasks']) or 'none'}")


if __name__ == "__main__":
    main()
