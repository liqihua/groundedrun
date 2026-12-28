"""Descriptive metrics from observations, without retrying tasks or imputing missing usage."""
from collections import Counter, defaultdict

from evaluate_agent import ratio


def measure(rows):
    """Averages cover the entire group or stay unknown. Count audited direct runs as zero."""
    n = len(rows)
    calls = [r["modelCalls"] for r in rows if r.get("modelCalls") is not None]
    metered = [r for r in rows if r.get("inputTokens") is not None and r.get("outputTokens") is not None]
    tokens = sum(r["inputTokens"] + r["outputTokens"] for r in metered)
    return dict(completion=ratio(sum(r["passed"] for r in rows), n),
                callCoverage=len(calls), tokenCoverage=len(metered),
                calls=sum(calls) if len(calls) == n else None,
                meanCalls=round(sum(calls) / n, 3) if n and len(calls) == n else None,
                tokens=tokens if len(metered) == n else None,
                meanTokens=round(tokens / n, 2) if n and len(metered) == n else None)


def paired_branches(rows):
    pairs = defaultdict(dict)
    for r in rows:
        if r["kind"] in ("branch_yes", "branch_no"):
            pairs[r["domain"], r["attempt"]][r["kind"]] = r["passed"]
    return ratio(sum(len(pair) == 2 and all(pair.values()) for pair in pairs.values()), len(pairs))


def analyze(rows, repeat):
    """Pair attempts by task, never by stream order. Keep the first attempt as its own cohort."""
    by_case = defaultdict(list)
    for r in rows:
        by_case[r["key"]].append(r)
    first = [r for r in rows if r["attempt"] == 1]
    consistent = sum(len(group) == repeat and {r["attempt"] for r in group} == set(range(1, repeat + 1))
                     and all(r["passed"] for r in group) for group in by_case.values())
    changed = [key for key, group in by_case.items() if len({r["passed"] for r in group}) > 1]

    def section(group):
        def grouped(key):
            buckets = defaultdict(list)
            for row in group:
                buckets[row.get(key) or "unknown"].append(row)
            return {name: measure(subset) for name, subset in buckets.items()}

        total = measure(group)
        failed = measure([r for r in group if not r["passed"]])
        return dict(total=total, kind=grouped("kind"), domain=grouped("domain"),
                    route=grouped("executionMode"),
                    five=measure([r for r in group if len(r["required"]) == 5]),
                    withModel=measure([r for r in group if r.get("modelCalls")]),
                    unsuccessful=failed,
                    failedTokenShare=round(failed["tokens"] / total["tokens"], 4) if total["tokens"] else None,
                    completedButFailed=sum(r.get("status") == "completed" and not r["passed"] for r in group),
                    branches=paired_branches(group),
                    issues=dict(Counter(issue for r in group for issue in dict.fromkeys(r["issues"])).most_common()))

    return dict(first=section(first), overall=section(rows),
                rounds=[measure([r for r in rows if r["attempt"] == n]) for n in range(1, repeat + 1)],
                alwaysPassed=ratio(consistent, len(by_case)), changed=changed)
