package com.asaa.cloud.console;

import com.microsoft.playwright.Page;

/** The console's own confirmation dialog, which replaced the browser's. */
final class ConsoleDialogs {

    private ConsoleDialogs() {
    }

    /** Confirms every question from now on, like {@code page.onDialog(Dialog::accept)} did. */
    static void acceptAll(Page page) {
        page.addLocatorHandler(page.locator("#confirm-dialog[open] #confirm-ok"), ok -> ok.click());
    }

    static void accept(Page page) {
        page.locator("#confirm-ok").click();
    }

    static void dismiss(Page page) {
        page.locator("#confirm-cancel").click();
    }

    static void signOut(Page page) {
        page.locator("#account-toggle").click();
        page.locator("#account-menu").getByText("Sign out").click();
    }
}
