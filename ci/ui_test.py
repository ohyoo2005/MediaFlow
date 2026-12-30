"""Drives the settings page in a real browser. Needs playwright with chromium."""
from playwright.sync_api import expect, sync_playwright

HOSTILE = "<img src=x onerror=window.pwned=1>"
TABS = ["overview", "grants", "sources", "channels", "records"]


def no_sideways_scroll(page, where):
    width = page.evaluate("document.documentElement.scrollWidth")
    assert width <= page.viewport_size["width"], f"{where}: page is {width}px wide"


def fits_a_phone(page):
    """U1: every tab works at 360px without sideways scrolling."""
    before = page.viewport_size
    page.set_viewport_size({"width": 360, "height": 740})
    for tab in TABS:
        page.click(f"#tab-{tab}")
        expect(page.locator(f"#panel-{tab}")).to_be_visible()
        no_sideways_scroll(page, tab)
    page.set_viewport_size(before)


def keyboard_moves_between_tabs(page):
    """U2: arrow keys move between tabs and focus follows."""
    page.focus("#tab-overview")
    for key, tab in [("ArrowRight", "grants"), ("End", "records"), ("ArrowRight", "overview"),
                     ("ArrowLeft", "records"), ("Home", "overview")]:
        page.keyboard.press(key)
        expect(page.locator(f"#tab-{tab}")).to_be_focused()
        expect(page.locator(f"#tab-{tab}")).to_have_attribute("aria-selected", "true")
        expect(page.locator(f"#panel-{tab}")).to_be_visible()


def run(base, token):
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch()
        page = browser.new_page()
        problems = []
        page.on("pageerror", lambda error: problems.append(str(error)))
        page.on("console", lambda m: "Content Security Policy" in m.text and problems.append(m.text))
        page.goto(base + "/admin/")

        page.set_viewport_size({"width": 360, "height": 740})
        no_sideways_scroll(page, "login")
        page.set_viewport_size({"width": 1280, "height": 800})

        page.fill("#token", "wrong-token-000000")
        page.click("#login button")
        expect(page.locator("#message")).to_contain_text("令牌")
        expect(page.locator("#app")).to_be_hidden()

        page.fill("#token", token)
        page.click("#login button")
        expect(page.locator("#app")).to_be_visible()

        expect(page.locator("#panel-channels")).to_be_hidden()
        keyboard_moves_between_tabs(page)

        # A11: a hostile name stays text
        page.click("#tab-channels")
        page.fill("#add-channel [name=group]", "ui")
        page.fill("#add-channel [name=name]", HOSTILE)
        page.click("#add-channel button")
        page.click("#save")
        expect(page.locator("#message")).to_contain_text("已保存")
        expect(page.locator("#channels")).to_contain_text(HOSTILE)
        assert page.locator("#app img").count() == 0
        assert page.evaluate("window.pwned") is None

        # a refused change is explained and nothing is lost from the form
        page.click("#tab-sources")
        page.fill("#add-source [name=id]", "bad")
        page.fill("#add-source [name=location]", "file:///etc/passwd/" + "x" * 200)
        page.click("#add-source button")
        page.click("#save")
        expect(page.locator("#message")).to_contain_text("sources.location")
        fits_a_phone(page)  # with a very long address and an unsaved change on screen
        page.click("#tab-sources")
        page.click("#reload")
        expect(page.locator("#sources")).not_to_contain_text("passwd")

        page.click("#tab-channels")
        page.locator("#channels tr", has_text=HOSTILE).get_by_role("button").click()
        page.click("#save")
        expect(page.locator("#message")).to_contain_text("已保存")
        expect(page.locator("#channels")).not_to_contain_text(HOSTILE)
        assert not problems, problems
        browser.close()
