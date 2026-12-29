"""Drives the settings page in a real browser. Needs playwright with chromium."""
from playwright.sync_api import expect, sync_playwright

HOSTILE = "<img src=x onerror=window.pwned=1>"


def run(base, token):
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch()
        page = browser.new_page()
        problems = []
        page.on("pageerror", lambda error: problems.append(str(error)))
        page.on("console", lambda m: "Content Security Policy" in m.text and problems.append(m.text))
        page.goto(base + "/admin/")

        page.fill("#token", "wrong-token-000000")
        page.click("#login button")
        expect(page.locator("#message")).to_contain_text("令牌")
        expect(page.locator("#app")).to_be_hidden()

        page.fill("#token", token)
        page.click("#login button")
        expect(page.locator("#app")).to_be_visible()

        # A11: a hostile name stays text
        page.fill("#add-channel [name=group]", "ui")
        page.fill("#add-channel [name=name]", HOSTILE)
        page.click("#add-channel button")
        page.click("#save")
        expect(page.locator("#message")).to_contain_text("已保存")
        expect(page.locator("#channels")).to_contain_text(HOSTILE)
        assert page.locator("#app img").count() == 0
        assert page.evaluate("window.pwned") is None

        # a refused change is explained and nothing is lost from the form
        page.fill("#add-source [name=id]", "bad")
        page.fill("#add-source [name=location]", "file:///etc/passwd")
        page.click("#add-source button")
        page.click("#save")
        expect(page.locator("#message")).to_contain_text("sources.location")
        page.click("#reload")
        expect(page.locator("#sources")).not_to_contain_text("passwd")

        page.locator("#channels tr", has_text=HOSTILE).get_by_role("button").click()
        page.click("#save")
        expect(page.locator("#message")).to_contain_text("已保存")
        expect(page.locator("#channels")).not_to_contain_text(HOSTILE)
        assert not problems, problems
        browser.close()
