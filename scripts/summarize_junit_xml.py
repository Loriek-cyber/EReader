#!/usr/bin/env python3
"""
Parses Gradle JUnit XML reports (TEST-*.xml) and writes a clear Markdown summary
suitable for $GITHUB_STEP_SUMMARY. Always exits 0 so summary generation never
masks the original test step result.
"""

import argparse
import glob
import os
import xml.etree.ElementTree as ET


def md_escape(text):
    return str(text).replace("|", "\\|").replace("\r", "").replace("\n", " ").strip()


def write_output(path, content):
    parent = os.path.dirname(os.path.abspath(path))
    if parent:
        os.makedirs(parent, exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        f.write(content)


def main():
    parser = argparse.ArgumentParser(description="Summarize JUnit XML test results to Markdown.")
    parser.add_argument("--results-dir", required=True, help="Directory containing TEST-*.xml files.")
    parser.add_argument("--output-md", required=True, help="Output Markdown file path.")
    parser.add_argument("--title", default="Unit Tests Summary", help="Heading title.")
    args = parser.parse_args()

    xml_files = sorted(glob.glob(os.path.join(args.results_dir, "TEST-*.xml")))
    if not os.path.isdir(args.results_dir) or not xml_files:
        content = (
            f"### {args.title}\n\n"
            f"❌ **No JUnit XML reports found** (`{args.results_dir}`) — "
            "compilation or Gradle setup failed before unit tests could execute.\n"
        )
        write_output(args.output_md, content)
        return

    total_tests = 0
    total_failures = 0
    total_errors = 0
    total_skipped = 0
    total_time = 0.0
    suites = []
    failed_cases = []

    for xml_path in xml_files:
        try:
            tree = ET.parse(xml_path)
            root = tree.getroot()
        except Exception as exc:
            suites.append({
                "name": os.path.basename(xml_path),
                "tests": 0,
                "passed": 0,
                "failures": 0,
                "errors": 1,
                "skipped": 0,
                "time": 0.0,
                "status": "❌ PARSE ERROR",
            })
            total_errors += 1
            failed_cases.append({
                "id": os.path.basename(xml_path),
                "message": f"XML parse error: {exc}",
                "trace": "",
            })
            continue

        suite_name = root.attrib.get("name") or os.path.basename(xml_path)
        t_count = int(root.attrib.get("tests", 0))
        f_count = int(root.attrib.get("failures", 0))
        e_count = int(root.attrib.get("errors", 0))
        s_count = int(root.attrib.get("skipped", 0))
        duration = float(root.attrib.get("time", 0.0) or 0.0)
        p_count = max(0, t_count - f_count - e_count - s_count)

        total_tests += t_count
        total_failures += f_count
        total_errors += e_count
        total_skipped += s_count
        total_time += duration

        if (f_count + e_count) > 0:
            status = "❌ FAILED"
        elif t_count > 0 and s_count == t_count:
            status = "⏭️ SKIPPED"
        else:
            status = "✅ PASSED"

        suites.append({
            "name": suite_name,
            "tests": t_count,
            "passed": p_count,
            "failures": f_count,
            "errors": e_count,
            "skipped": s_count,
            "time": duration,
            "status": status,
        })

        for tc in root.findall("testcase"):
            cls = tc.attrib.get("classname", suite_name)
            tc_name = tc.attrib.get("name", "unknown")
            for tag in ("failure", "error"):
                node = tc.find(tag)
                if node is not None:
                    msg = node.attrib.get("message", "") or tag.upper()
                    body_lines = (node.text or "").replace("\r\n", "\n").splitlines()[:25]
                    failed_cases.append({
                        "id": f"{cls}#{tc_name}",
                        "message": msg,
                        "trace": "\n".join(body_lines).strip(),
                    })

    total_passed = max(0, total_tests - total_failures - total_errors - total_skipped)
    overall_ok = (total_failures + total_errors) == 0 and total_tests > 0
    badge = "✅ Passed" if overall_ok else "❌ Failed"

    lines = [
        f"### {args.title}",
        "",
        (
            f"**Status:** {badge} | "
            f"**Total:** {total_tests} | "
            f"**Passed:** {total_passed} | "
            f"**Failed:** {total_failures} | "
            f"**Errors:** {total_errors} | "
            f"**Skipped:** {total_skipped} | "
            f"**Duration:** {total_time:.2f}s"
        ),
        "",
        "| Suite | Status | Tests | Passed | Failed | Skipped | Time |",
        "|---|---|---:|---:|---:|---:|---:|",
    ]
    for s in suites:
        lines.append(
            f"| `{md_escape(s['name'])}` | {s['status']} | {s['tests']} | {s['passed']} | "
            f"{s['failures'] + s['errors']} | {s['skipped']} | {s['time']:.2f}s |"
        )

    if failed_cases:
        lines.extend(["", "#### Failed Test Cases", ""])
        for fc in failed_cases:
            lines.append(f"- **`{fc['id']}`**: {md_escape(fc['message'])}")
            if fc["trace"]:
                lines.extend([
                    "  <details><summary>Stack trace (first 25 lines)</summary>",
                    "",
                    "  ```text",
                    *[f"  {ln}" for ln in fc["trace"].splitlines()],
                    "  ```",
                    "",
                    "  </details>",
                ])

    lines.append("")
    write_output(args.output_md, "\n".join(lines))


if __name__ == "__main__":
    main()
