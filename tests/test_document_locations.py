"""Integration checks with real files. Run on an isolated GroundedRun instance."""

import io
import os
import secrets
import time
import unittest
import uuid

from test_library_access import Client


def pdf(amount=450, page=2):
    from reportlab.pdfbase import pdfmetrics
    from reportlab.pdfbase.cidfonts import UnicodeCIDFont
    from reportlab.pdfgen.canvas import Canvas

    output = io.BytesIO()
    pdfmetrics.registerFont(UnicodeCIDFont("STSong-Light"))
    canvas = Canvas(output)
    for _ in range(page - 1):
        canvas.showPage()
    canvas.setFont("STSong-Light", 14)
    canvas.drawString(40, 740, f"去杭州出差，员工住宿费报销上限为每人每晚 {amount} 元。")
    canvas.save()
    return output.getvalue()


def word():
    from docx import Document

    doc = Document()
    doc.add_heading("差旅制度", level=1)
    doc.add_heading("杭州住宿", level=2)
    doc.add_paragraph()
    doc.add_table(rows=1, cols=1).cell(0, 0).text = (
        "去杭州出差，员工住宿费报销上限为每人每晚 450 元。"
    )
    output = io.BytesIO()
    doc.save(output)
    return output.getvalue()


def excel():
    from openpyxl import Workbook

    wb = Workbook()
    sheet = wb.create_sheet("杭州标准")
    sheet["B7"] = "去杭州出差，员工住宿费报销上限为每人每晚"
    sheet["D7"] = "450 元。"
    output = io.BytesIO()
    wb.save(output)
    return output.getvalue()


def upload(
    client, library, filename, content, path="/knowledge/documents?createOnly=true", status=201
):
    boundary = uuid.uuid4().hex
    prefix = (
        f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{filename}"'
        "\r\nContent-Type: application/octet-stream\r\n\r\n"
    ).encode()
    return client.call(
        path,
        method="POST",
        library=library,
        data=prefix + content + f"\r\n--{boundary}--\r\n".encode(),
        content_type=f"multipart/form-data; boundary={boundary}",
        status=status,
    )


def wait_version(client, library, document, number, failed=False):
    for _ in range(90):
        rows = client.call("/knowledge/documents", library=library)
        item = next(row for row in rows if row["id"] == document)
        if item["parseState"] == "failed":
            if failed:
                return item
            raise AssertionError(item["parseError"])
        if item["searchableVersion"] == number and not failed:
            return item
        time.sleep(0.5)
    raise AssertionError(item)


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires an isolated API and database")
class DocumentLocationsTest(unittest.TestCase):
    def setUp(self):
        self.api = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])

    def test_preview_access_and_corrected_format(self):
        library = self.api.call(
            "/libraries",
            method="POST",
            data={"name": "解析权限-" + uuid.uuid4().hex[:8]},
            status=201,
        )["id"]
        reader = Client(os.environ["GROUNDEDRUN_TEST_API"])
        name = "reader" + uuid.uuid4().hex[:12]
        reader.sign_in(name, secrets.token_urlsafe(24), register=True)
        self.api.call(
            f"/libraries/{library}/members",
            method="PUT",
            data={"username": name, "role": "READER"},
            status=204,
        )

        content = pdf()
        wrong = upload(self.api, library, "policy.docx", content)
        wait_version(self.api, library, wrong["documentId"], 1, failed=True)
        versions = "/knowledge/documents/" + wrong["documentId"] + "/versions"
        reader.call(
            versions + "/" + wrong["versionId"] + "/retry-parse",
            method="POST",
            library=library,
            status=403,
        )
        corrected = upload(self.api, library, "policy.pdf", content, path=versions)
        self.assertEqual(corrected["number"], 2)
        wait_version(self.api, library, wrong["documentId"], 2)
        preview = versions + "/" + corrected["versionId"] + "/pdf"
        self.assertEqual(reader.call(preview, library=library), content)
        self.api.call(f"/libraries/{library}/members/{name}", method="DELETE", status=204)
        reader.call(preview, library=library, status=403)

    def test_locations_and_version_history(self):
        for ext, make_file, expected in [
            ("pdf", pdf, {"type": "pdf", "page": 2}),
            ("docx", word, {"type": "word", "paragraph": 4, "headingPath": "差旅制度 / 杭州住宿"}),
            ("xlsx", excel, {"type": "excel", "sheet": "杭州标准", "range": "B7:D7"}),
        ]:
            with self.subTest(ext=ext):
                library = self.api.call(
                    "/libraries",
                    method="POST",
                    data={"name": "定位验证-" + uuid.uuid4().hex[:8]},
                    status=201,
                )["id"]
                content = make_file()
                doc = upload(self.api, library, "policy." + ext, content)
                wait_version(self.api, library, doc["documentId"], 1)
                versions = "/knowledge/documents/" + doc["documentId"] + "/versions"
                path = versions + "/" + doc["versionId"]
                self.assertEqual(self.api.call(path + "/original", library=library), content)
                snap = self.api.call(path, library=library)
                hit = next(c for c in snap["chunks"] if c["location"] == expected)
                self.assertIn("450", snap["text"][hit["startOffset"] : hit["endOffset"]])
                results = self.api.call(
                    "/knowledge/search",
                    method="POST",
                    library=library,
                    data={"question": "杭州住宿费上限"},
                )
                self.assertIn(expected, [r["source"]["location"] for r in results])
                answer = self.api.ask(library, str(uuid.uuid4()))
                source = answer["citations"][0]["source"]
                self.assertEqual(
                    (source["versionId"], source["chunkId"], source["location"]),
                    (doc["versionId"], hit["id"], expected),
                )
                if ext == "pdf":
                    self.assertEqual(self.api.call(path + "/pdf", library=library), content)
                    newer = upload(self.api, library, "new.pdf", pdf(500, 3), path=versions)
                    wait_version(self.api, library, doc["documentId"], 2)
                    results = self.api.call(
                        "/knowledge/search",
                        method="POST",
                        library=library,
                        data={"question": "杭州住宿费上限"},
                    )
                    self.assertEqual(
                        (
                            results[0]["source"]["versionId"],
                            results[0]["source"]["location"]["page"],
                        ),
                        (newer["versionId"], 3),
                    )
                    self.assertEqual(
                        self.api.call("/chat/runs/" + answer["runId"], library=library)["run"][
                            "citations"
                        ][0]["source"],
                        source,
                    )
                    self.assertEqual(self.api.call(path, library=library)["chunks"], snap["chunks"])
                    broken = upload(
                        self.api, library, "broken.pdf", b"Invalid document", path=versions
                    )
                    row = wait_version(self.api, library, doc["documentId"], 3, failed=True)
                    self.assertEqual(row["searchableVersion"], 2)
                    broken_path = versions + "/" + broken["versionId"]
                    self.assertEqual(self.api.call(broken_path, library=library)["chunks"], [])
                    self.api.call(
                        broken_path + "/retry-parse", library=library, method="POST", status=204
                    )
                    self.assertTrue(
                        wait_version(self.api, library, doc["documentId"], 3, failed=True)[
                            "parseError"
                        ]
                    )


if __name__ == "__main__":
    unittest.main()
