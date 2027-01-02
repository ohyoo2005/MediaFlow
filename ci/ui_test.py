"""Drives the settings page in a real browser. Needs playwright with chromium."""
from playwright.sync_api import expect, sync_playwright

HOSTILE = "<img src=x onerror=window.pwned=1>"
TABS = ["overview", "grants", "sources", "channels", "records", "settings"]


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
    for key, tab in [("ArrowRight", "grants"), ("End", "settings"), ("ArrowRight", "overview"),
                     ("ArrowLeft", "settings"), ("ArrowDown", "overview"), ("ArrowUp", "settings"), ("Home", "overview")]:
        page.keyboard.press(key)
        expect(page.locator(f"#tab-{tab}")).to_be_focused()
        expect(page.locator(f"#tab-{tab}")).to_have_attribute("aria-selected", "true")
        expect(page.locator(f"#panel-{tab}")).to_be_visible()


def add(page, kind, **fields):
    """New entries are typed into a dialog."""
    page.click(f"#new-{kind}")
    form = page.locator(f"#add-{kind}")
    expect(form).to_be_visible()
    for name, value in fields.items():
        form.locator(f"[name={name}]").fill(value)
    form.locator("[type=submit]").click()
    expect(form).to_be_hidden()


def settings_are_validated_and_kept(page):
    page.click("#tab-settings")
    expect(page.locator("#https-fields")).to_be_hidden()
    page.locator("#settings [name=https]").check()
    expect(page.locator("#https-fields")).to_be_visible()
    page.fill("#settings [name=domain]", "tv.example.org")
    page.fill("#settings [name=email]", "owner@nowhere")  # the browser accepts it, the server does not
    page.locator("#settings [name=acceptTerms]").check()
    page.click("#save-settings")
    expect(page.locator("#message")).to_contain_text("邮箱")
    page.locator("#settings [name=https]").uncheck()
    page.fill("#settings [name=refreshHours]", "12")
    page.click("#save-settings")
    expect(page.locator("#message")).to_contain_text("已保存")
    page.reload()
    page.click("#tab-settings")
    expect(page.locator("#settings [name=refreshHours]")).to_have_value("12")


def a_device_gets_a_link_and_loses_it(page, base):
    page.click("#tab-devices")
    page.click("#new-device")
    page.fill("#add-device [name=name]", "ui phone")
    page.click("#add-device [type=submit]")
    expect(page.locator("#access-qr")).to_be_visible()
    shown = page.locator("#access-links code").nth(1).inner_text()
    # the link may name another of this machine's addresses: keep the one the test can reach
    link = base + "/sub/" + shown.split("/sub/")[1]
    no_sideways_scroll(page, "device link")
    page.click("#dlg-access button.primary")

    player = page.context.browser.new_page()
    refused = []
    player.on("console", lambda m: "Content Security Policy" in m.text and refused.append(m.text))
    player.goto(link)
    expect(player.locator("#channel-list")).to_be_visible()
    assert not refused, refused

    page.once("dialog", lambda dialog: dialog.accept())
    page.locator("#devices tr", has_text="ui phone").get_by_role("button", name="吊销 ui phone").click()
    expect(page.locator("#devices")).not_to_contain_text("ui phone")
    assert player.goto(link.replace("player/index.html", "playlist.m3u")).status == 401
    player.close()


CHOSEN = "browser-password-1"


def first_run(base, token, listing):
    """The guide a new installation shows: a list, what may be played, done."""
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch()
        page = browser.new_page(viewport={"width": 360, "height": 740})
        problems = []
        page.on("pageerror", lambda error: problems.append(str(error)))
        page.on("console", lambda m: "Content Security Policy" in m.text and problems.append(m.text))
        page.goto(base + "/admin/index.html#token=" + token)
        # the initial password only serves to set one's own
        expect(page.locator("#password-page")).to_be_visible()
        no_sideways_scroll(page, "first password")
        page.fill("#first-password [name=password]", CHOSEN)
        page.fill("#first-password [name=again]", CHOSEN + "x")
        page.click("#first-password [type=submit]")
        expect(page.locator("#message")).to_contain_text("不一致")
        page.fill("#first-password [name=again]", CHOSEN)
        page.click("#first-password [type=submit]")
        expect(page.locator("#wizard")).to_be_visible()
        no_sideways_scroll(page, "wizard step 1")
        page.fill("#step-1 [name=url]", listing)
        page.click("#step-1 [type=submit]")
        expect(page.locator("#step-2")).to_be_visible()
        no_sideways_scroll(page, "wizard step 2")
        page.fill("#basis", "browser test")
        # the list address is the only host here, named by the owner, so the check may start at once
        page.click("#step-2 [type=submit]")
        expect(page.locator("#step-3")).to_be_visible()
        expect(page.locator("#check-summary")).to_contain_text("可访问 1 个", timeout=30_000)
        expect(page.locator("#results input").first).to_be_checked()
        no_sideways_scroll(page, "wizard step 3")
        page.click("#add")
        expect(page.locator("#step-4")).to_be_visible()
        no_sideways_scroll(page, "wizard step 4")

        with page.context.expect_page() as opened:
            page.click("#done-player")
        player = opened.value
        external = []
        player.on("request", lambda r: not r.url.startswith((base, "blob:", "data:")) and external.append(r.url))
        player.on("pageerror", lambda error: problems.append(str(error)))
        player.on("console", lambda m: "Content Security Policy" in m.text and problems.append(m.text))
        player.reload()
        expect(player.locator("#channel-list")).to_be_visible()
        expect(player.locator("body")).to_contain_text("MediaFlow")

        page.click("#to-admin")
        expect(page.locator("#app")).to_be_visible()
        page.click("#tab-settings")
        expect(page.locator("#autostart")).to_be_checked()
        no_sideways_scroll(page, "settings")
        with page.expect_download() as saved:
            page.click("#export")
        assert saved.value.suggested_filename == "mediaflow-config.json"
        assert not problems and not external, (problems, external)
        browser.close()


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
        page.click("#login [type=submit]")
        expect(page.locator("#message")).to_contain_text("密码")
        expect(page.locator("#app")).to_be_hidden()

        page.fill("#token", token)
        page.click("#login [type=submit]")
        expect(page.locator("#app")).to_be_visible()

        expect(page.locator("#panel-channels")).to_be_hidden()
        keyboard_moves_between_tabs(page)

        # A11: a hostile name stays text
        page.click("#tab-channels")
        add(page, "channel", group="ui", name=HOSTILE)
        page.click("#save")
        expect(page.locator("#message")).to_contain_text("已保存")
        expect(page.locator("#channels")).to_contain_text(HOSTILE)
        assert page.locator("#app img").count() == 0
        assert page.evaluate("window.pwned") is None

        # a refused change is explained and nothing is lost from the form
        page.click("#tab-sources")
        add(page, "source", id="bad", location="file:///etc/passwd/" + "x" * 200)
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
        settings_are_validated_and_kept(page)
        a_device_gets_a_link_and_loses_it(page, base)

        # the tray icon opens the page with the token in the fragment, which must not stay in the address bar
        other = browser.new_page()
        other.goto(base + "/admin/index.html#token=" + token)
        expect(other.locator("#app")).to_be_visible()
        assert "token" not in other.url, other.url
        assert not problems, problems
        browser.close()
