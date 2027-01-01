"""Replay the 96 hybrid cases with no chat model. Count scripted confirmations separately."""
import argparse
import json
import os
from functools import partial

import agent_guard_cases as guards
import agent_hybrid as hybrid
import evaluate_agent as common
import evaluate_agent_domains as domains
from test_agent_stream import RUNS, post_stream, stream
from test_library_access import Client


def replay(api, lib):
    files = hybrid.FILES["hybrid"]
    docs = domains.inspect(api, lib, files, guards.SOURCES)
    grade = partial(domains.guard_evidence, files=files)
    check_events = partial(domains.guard_events, docs=docs)

    def verify(case, events):
        detail = api.call(RUNS + "/" + events[0][1]["runId"], library=lib)
        run = detail["run"]
        row = common.judge(case, docs, events, detail, grade, check_events)
        if (any(run[k] != 0 for k in ("maxModelCalls", "startedCalls", "modelCalls", "meteredCalls"))
                or row["inputTokens"] != 0 or row["outputTokens"] != 0
                or any(k in ("planning_model", "tool_selected") for k, _ in events)):
            raise ValueError(f"{case.key}: zero cost not verified")
        return run, row

    rows = []
    for case in hybrid.cohort("hybrid"):
        events = list(stream(api, lib, case.task, maxModelCalls=0))
        first, row = verify(case, events)
        assisted = first["status"] == "clarification"
        if assisted:
            # This is a scripted user answer derived from the fixture's intent, never a model prediction.
            if (case.kind != "per_file" or first["routeReason"] != "NO_MODEL_BUDGET"
                    or [k for k, _ in events] != ["started", "summarizing", "done"]
                    or events[-1][1]["steps"] or first["executionMode"] != "clarify"
                    or "EACH" not in {o["key"] for o in events[-1][1]["clarification"]["options"]}):
                raise ValueError(f"{case.key}: unexpected clarification or early dispatch")
            path = RUNS + "/" + first["runId"] + "/resume/stream"
            child, row = verify(case, list(post_stream(api, lib, path, {"choice": "EACH"})))
            if (child["parentRunId"] != first["runId"] or child["resumeChoice"] != "EACH"
                    or child["routeReason"] != "USER_CHOICE"):
                raise ValueError(f"{case.key}: missing continuation link")
        if not row["passed"]:
            raise ValueError(f"{case.key}: {row['issues']}")
        rows.append(dict(key=case.key, assisted=assisted, initial=first["runId"], final=row["runId"]))
    if domains.inspect(api, lib, files, guards.SOURCES) != docs:
        raise ValueError("Fixtures changed during replay")
    return dict(firstPass=sum(not r["assisted"] for r in rows), completed=len(rows),
                confirmations=[r["key"] for r in rows if r["assisted"]], modelCalls=0, tokens=0, runs=rows)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--library", required=True, help="Disposable library created by --split hybrid")
    args = parser.parse_args()
    client = Client(os.environ["GROUNDEDRUN_TEST_API"])
    client.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
    print(json.dumps(replay(client, args.library), indent=2))
