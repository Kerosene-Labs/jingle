(() => {
    "use strict";

    const DRAWER_EXIT_MS = 200;
    const MODAL_EXIT_MS = 150;

    let activeModal = null;
    let activeTrigger = null;
    let onConfirmAction = null;
    let modalCloseTimer = null;

    function prefersReducedMotion() {
        return window.matchMedia && window.matchMedia("(prefers-reduced-motion: reduce)").matches;
    }

    function getModalElements() {
        const root = document.getElementById("jingle-confirm-modal");
        if (!root) return null;
        return {
            root,
            title: document.getElementById("jingle-confirm-title"),
            message: document.getElementById("jingle-confirm-message"),
            confirmBtn: document.getElementById("jingle-confirm-accept"),
            cancelBtn: document.getElementById("jingle-confirm-cancel")
        };
    }

    function openConfirmModal(question, triggerEl, onConfirm) {
        const modal = getModalElements();
        if (!modal) {
            onConfirm();
            return;
        }
        if (modalCloseTimer) {
            window.clearTimeout(modalCloseTimer);
            modalCloseTimer = null;
        }

        const isDelete = /delete|remove/i.test(question);
        modal.title.textContent = isDelete ? "Confirm deletion" : "Please confirm";
        modal.message.textContent = question || "Are you sure you want to continue?";
        modal.confirmBtn.textContent = isDelete ? "Delete" : "Confirm";
        modal.confirmBtn.classList.toggle("jingle-delete-btn", isDelete);
        modal.confirmBtn.classList.toggle("jingle-create-btn", !isDelete);

        activeModal = modal;
        activeTrigger = triggerEl || document.activeElement;
        onConfirmAction = onConfirm;

        modal.root.hidden = false;
        modal.root.classList.remove("is-closing");
        // Force reflow so transition runs from initial state.
        void modal.root.offsetWidth;
        modal.root.classList.add("is-open");

        modal.cancelBtn.focus();
    }

    function closeConfirmModal(restoreFocus) {
        if (!activeModal) return;
        const modal = activeModal;
        const trigger = activeTrigger;

        activeModal = null;
        activeTrigger = null;
        onConfirmAction = null;

        modal.root.classList.remove("is-open");
        modal.root.classList.add("is-closing");

        const finish = () => {
            modal.root.hidden = true;
            modal.root.classList.remove("is-closing");
            modalCloseTimer = null;
        };

        if (prefersReducedMotion()) {
            finish();
        } else {
            modalCloseTimer = window.setTimeout(finish, MODAL_EXIT_MS);
        }

        if (restoreFocus && trigger && typeof trigger.focus === "function" && document.contains(trigger)) {
            trigger.focus();
        }
    }

    function animateDrawerOut(drawerContainer) {
        const panel = drawerContainer.querySelector(".jingle-drawer");
        const backdrop = drawerContainer.querySelector(".jingle-drawer-backdrop");
        if (!panel && !backdrop) return;
        if (prefersReducedMotion()) return;

        const ghost = document.createElement("div");
        ghost.className = "jingle-drawer-exit-layer";
        ghost.setAttribute("aria-hidden", "true");

        if (backdrop) {
            const backdropClone = backdrop.cloneNode(false);
            backdropClone.classList.add("is-closing");
            backdropClone.removeAttribute("hx-get");
            backdropClone.removeAttribute("hx-target");
            backdropClone.removeAttribute("hx-swap");
            ghost.appendChild(backdropClone);
        }
        if (panel) {
            const panelClone = panel.cloneNode(true);
            panelClone.classList.add("is-closing");
            panelClone.removeAttribute("role");
            panelClone.removeAttribute("aria-modal");
            ghost.appendChild(panelClone);
        }

        document.body.appendChild(ghost);
        window.setTimeout(() => ghost.remove(), DRAWER_EXIT_MS + 40);
    }

    // Replace native browser confirm() dialogs triggered by hx-confirm with our styled modal.
    document.addEventListener("htmx:confirm", (evt) => {
        const question = evt.detail && evt.detail.question;
        if (!question) return;
        evt.preventDefault();
        openConfirmModal(question, evt.target, () => {
            evt.detail.issueRequest(true);
        });
    });

    // Coordinate slide-in (skip when re-rendering an already open drawer) and slide-out transitions.
    document.addEventListener("htmx:beforeSwap", (evt) => {
        const target = evt.detail && evt.detail.target;
        if (!target || target.id !== "drawer") return;

        const hadDrawer = Boolean(target.querySelector(".jingle-drawer"));
        const response = String(evt.detail.serverResponse || "");
        const parsed = document.createElement("template");
        parsed.innerHTML = response;
        const hasIncomingDrawer = Boolean(parsed.content.querySelector(".jingle-drawer"));

        if (hadDrawer && hasIncomingDrawer) {
            target.classList.add("jingle-drawer-no-enter");
        } else {
            target.classList.remove("jingle-drawer-no-enter");
        }

        if (hadDrawer && !hasIncomingDrawer) {
            animateDrawerOut(target);
        }
    });

    document.addEventListener("htmx:afterSwap", (evt) => {
        const target = evt.detail && evt.detail.target;
        if (!target || target.id !== "drawer") return;
        if (!target.querySelector(".jingle-drawer")) {
            target.classList.remove("jingle-drawer-no-enter");
        }
    });

    // Wire modal buttons & backdrop click.
    document.addEventListener("click", (evt) => {
        if (!activeModal) return;
        const target = evt.target;
        if (!(target instanceof Element)) return;

        if (target.closest("#jingle-confirm-accept")) {
            const action = onConfirmAction;
            closeConfirmModal(false);
            if (action) action();
            return;
        }
        if (target.closest("#jingle-confirm-cancel") || target.closest("[data-jingle-modal-close]")) {
            closeConfirmModal(true);
        }
    });

    // Escape closes modal first, then record drawer, then left nav drawer.
    document.addEventListener("keydown", (evt) => {
        if (evt.key === "Escape") {
            if (activeModal) {
                evt.preventDefault();
                closeConfirmModal(true);
                return;
            }
            const drawerClose = document.querySelector("#drawer .jingle-drawer-close");
            if (drawerClose instanceof HTMLElement) {
                evt.preventDefault();
                drawerClose.click();
                return;
            }
            const navToggle = document.getElementById("jingle-nav-toggle");
            if (navToggle instanceof HTMLInputElement && navToggle.checked) {
                evt.preventDefault();
                navToggle.checked = false;
            }
            return;
        }

        // Keep Tab focus trapped inside the confirmation modal while open.
        if (evt.key === "Tab" && activeModal) {
            const focusable = [activeModal.cancelBtn, activeModal.confirmBtn];
            const index = focusable.indexOf(document.activeElement);
            evt.preventDefault();
            const next = evt.shiftKey
                ? (index <= 0 ? focusable.length - 1 : index - 1)
                : (index === focusable.length - 1 ? 0 : index + 1);
            focusable[next].focus();
        }
    });
})();
