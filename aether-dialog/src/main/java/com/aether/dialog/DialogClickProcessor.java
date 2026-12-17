package com.aether.dialog;

import com.aether.action.ActionResult;
import com.aether.dialog.ast.DialogSpec.After;
import com.aether.dialog.ast.DialogSpec.Gate;
import com.aether.dialog.ast.DialogSpec.Input;
import com.aether.dialog.ast.DialogSpec.MultiOption;
import com.aether.dialog.ast.DialogSpec.Select;
import com.aether.dialog.ast.DialogSpec.Slider;
import io.papermc.paper.dialog.DialogResponseView;
import net.kyori.adventure.audience.Audience;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * Click handling, form drift verification, reaction execution, screen/page navigation,
 * and post-click settlement extracted from {@link DialogSessionManager}.
 */
final class DialogClickProcessor {

    private final DialogSessionManager mgr;

    DialogClickProcessor(DialogSessionManager mgr) {
        this.mgr = mgr;
    }

    void click(DialogSessionManager.View view, CompiledDialog compiled, Audience audience, DialogResponseView response,
               List<FormValidationPipeline.InputLimits> limits, boolean validate, boolean cancel,
               Gate original, Gate variant, CompiledDialog.ButtonPlan plan, Map<String, Object> row,
               String binding, String argument) {
        if (!(audience instanceof Player player)) return;
        var session = view.session();
        long clickNow = System.nanoTime();
        if (!player.getUniqueId().equals(session.player.getUniqueId()) || !mgr.current(session)
                || session.view != view || clickNow - view.deadline() >= 0) return;
        long minDelayNanos = TimeUnit.MILLISECONDS.toNanos(compiled.spec().options().minClickDelay());
        if (minDelayNanos > 0 && session.lastClick != 0L && clickNow - session.lastClick < minDelayNanos) return;
        if (!view.consumed().compareAndSet(false, true)) return;
        if (isStale(compiled, session)) {
            mgr.scheduler().runHereOrForEntity(player, () -> {
                if (mgr.current(session) && session.view == view) mgr.closeStale(session);
            }, null);
            return;
        }
        Map<String, Object> raw = response == null ? Map.of() : FormValidationPipeline.read(limits, response);
        mgr.scheduler().runHereOrForEntity(player, () -> processClickOnEntity(
                view, compiled, player, session, response, raw, limits, validate, cancel,
                original, variant, plan, row, binding, argument, minDelayNanos), null);
    }

    private void processClickOnEntity(
            DialogSessionManager.View view, CompiledDialog compiled, Player player, DialogSessionManager.Session session,
            DialogResponseView response, Map<String, Object> raw, List<FormValidationPipeline.InputLimits> limits,
            boolean validate, boolean cancel, Gate original, Gate variant, CompiledDialog.ButtonPlan plan,
            Map<String, Object> row, String binding, String argument, long minDelayNanos
    ) {
        if (!mgr.current(session) || session.view != view || session.inFlight) return;
        if (isStale(compiled, session)) {
            mgr.closeStale(session);
            return;
        }
        DialogSessionManager.Session activeSession = mgr.activateClickSession(session, compiled, player, view);
        long now = System.nanoTime();
        if (minDelayNanos > 0 && activeSession.lastClick != 0L && now - activeSession.lastClick < minDelayNanos) {
            mgr.render(activeSession, true);
            return;
        }
        activeSession.lastClick = now;
        DialogSessionManager.updateLiveVars(activeSession, activeSession.liveVars);
        var ctx = new DialogActionContext(mgr, activeSession, compiled, player, activeSession.submitted, row);
        if (!PaperDialogRenderer.allows(compiled.spec().gate(), ctx) || !PaperDialogRenderer.allows(original, ctx)
                || !PaperDialogRenderer.allows(variant, ctx)) {
            mgr.event(activeSession, "deny");
            mgr.close(activeSession, false);
            return;
        }
        if (response != null) {
            if (hasFieldDrift(compiled, activeSession, limits)) {
                mgr.error(activeSession, DialogMessages.resolve(mgr.registry().messages(), player, player.locale(),
                        DialogMessages.KEY_FIELDS_CHANGED, null, "", Map.of()));
                return;
            }
            var result = FormValidationPipeline.validate(limits, raw, activeSession.submitted.values(), activeSession.draft);
            activeSession.draft = result.draft();
            if (validate && result.error() != null) {
                mgr.error(activeSession, DialogMessages.resolveError(mgr.registry().messages(), player, player.locale(),
                        result.error(), ctx::value));
                return;
            }
            activeSession.submitted = result.submission();
            ctx = new DialogActionContext(mgr, activeSession, compiled, player, activeSession.submitted, row);
        }
        executeClickBody(activeSession, view, compiled, player, ctx, validate, cancel, plan, row, binding, argument);
    }

    private void executeClickBody(
            DialogSessionManager.Session activeSession, DialogSessionManager.View view, CompiledDialog compiled,
            Player player, DialogActionContext ctx, boolean validate, boolean cancel, CompiledDialog.ButtonPlan plan,
            Map<String, Object> row, String binding, String argument
    ) {
        boolean inlineClick = binding != null;
        boolean shouldCommit = validate && !cancel && !inlineClick;
        activeSession.committing = shouldCommit;
        try {
            var validator = validate ? mgr.registry().validator(compiled.spec().id()) : null;
            if (validator != null) {
                String problem = validator.apply(ctx);
                if (problem != null) {
                    activeSession.committing = false;
                    mgr.error(activeSession, problem);
                    return;
                }
            }
            activeSession.error = null;
            if (cancel) mgr.cancel(activeSession);
            if (inlineClick) {
                var handler = mgr.registry().action(binding);
                if (handler == null) {
                    activeSession.committing = false;
                    mgr.error(activeSession, DialogMessages.resolve(mgr.registry().messages(), player, player.locale(),
                            DialogMessages.KEY_UNKNOWN_ACTION, "commands.failed", "", Map.of("action", binding)));
                    return;
                }
                var result = handler.apply(ctx.withRow(DialogActionEngine.withArgument(row, argument)));
                if (result instanceof ActionResult.Fail failure) {
                    activeSession.committing = false;
                    mgr.error(activeSession, failure.message());
                    return;
                }
            } else if (plan != null) {
                ctx.onDeferredComplete(result -> {
                    if (result instanceof ActionResult.Fail failure) {
                        activeSession.committing = false;
                        activeSession.committed = false;
                        mgr.error(activeSession, failure.message());
                    } else {
                        if (shouldCommit) activeSession.committed = true;
                        activeSession.committing = false;
                        settle(activeSession, view, compiled, validate, cancel, false, false);
                    }
                });
                var result = plan.reactions().execute(ctx);
                if (result instanceof ActionResult.Fail failure) {
                    activeSession.committing = false;
                    activeSession.committed = false;
                    mgr.error(activeSession, failure.message());
                    return;
                }
                if (result.suspended()) return;
            }
        } catch (RuntimeException failure) {
            activeSession.committing = false;
            activeSession.committed = false;
            mgr.plugin().getLogger().log(Level.WARNING, "Dialog action failed for " + compiled.spec().id(), failure);
            mgr.error(activeSession, DialogMessages.KEY_ACTION_FAILED);
            return;
        }
        activeSession.committing = false;
        boolean emptyAction = !inlineClick && (plan == null || (plan.nativeAction() == null && plan.reactions().plan().isEmpty()));
        settle(activeSession, view, compiled, validate, cancel, inlineClick, emptyAction);
    }

    private boolean isStale(CompiledDialog compiled, DialogSessionManager.Session session) {
        return mgr.registry().compiled(compiled.spec().id()) != compiled
                || mgr.registry().compiled(session.compiled.spec().id()) != session.compiled;
    }

    private boolean hasFieldDrift(CompiledDialog compiled, DialogSessionManager.Session session,
                                  List<FormValidationPipeline.InputLimits> limits) {
        var currentPage = compiled.spec().pages().get(session.page);
        var fieldCtx = mgr.context(session);
        var renderedKeys = new HashSet<String>(limits.size());
        for (var input : limits) {
            if (!PaperDialogRenderer.allows(input.field().gate(), fieldCtx)) return true;
            renderedKeys.add(input.field().key());
        }
        if (currentPage != null) {
            for (var declared : currentPage.inputs()) {
                if (PaperDialogRenderer.allows(declared.field().gate(), fieldCtx)
                        && !renderedKeys.contains(declared.field().key())
                        && !isOptionEmptyHidden(declared, fieldCtx)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isOptionEmptyHidden(Input input, DialogActionContext ctx) {
        return switch (input) {
            case Select s -> !s.errorOnEmpty() && s.options().isEmpty()
                    && (s.source() == null || mgr.registry().options(s.source().id(), ctx).isEmpty());
            case MultiOption m -> m.min() == 0 && m.options().isEmpty()
                    && (m.source() == null || mgr.registry().options(m.source().id(), ctx).isEmpty());
            case Slider _ -> true;
            default -> false;
        };
    }

    private void settle(DialogSessionManager.Session session, DialogSessionManager.View view, CompiledDialog compiled,
                        boolean validate, boolean cancel, boolean inlineClick, boolean emptyAction) {
        if (!mgr.current(session) || session.view != view || session.inFlight || session.aside) return;
        if (cancel && compiled.spec().options().backOnClose()) {
            mgr.back(session);
            return;
        }
        if (inlineClick) {
            if (compiled.spec().options().after() != After.CLOSE && !session.forceClose) mgr.render(session, true);
            return;
        }
        if (validate && !cancel) session.committed = true;
        if (compiled.spec().options().after() == After.NONE && !cancel && !emptyAction && !session.forceClose) {
            mgr.render(session, true);
        } else {
            mgr.scheduler().runForEntityLater(session.player, () -> {
                if (mgr.current(session) && session.view == view && !session.inFlight && !session.aside) {
                    mgr.finishActive(session, cancel, compiled.spec().options().after() != After.CLOSE && !session.forceClose);
                }
            }, null, 1);
        }
    }

    void openScreen(DialogSessionManager.Session session, String reference) {
        String trimmed = reference.strip();
        int space = trimmed.indexOf(' ');
        String head = space < 0 ? trimmed : trimmed.substring(0, space);
        String tail = space < 0 ? "" : trimmed.substring(space + 1).strip();
        int separator = head.indexOf(':');
        String channel = separator < 0 ? "dialog" : head.substring(0, separator);
        String id = separator < 0 ? head : head.substring(separator + 1);
        if (channel.equals("dialog")) {
            if (mgr.registry().compiled(id) == null) {
                mgr.error(session, DialogMessages.resolve(mgr.registry().messages(), session.player, session.player.locale(),
                        DialogMessages.KEY_UNKNOWN_DIALOG, "commands.failed", "", Map.of("dialog", id)));
                return;
            }
            Map<String, Object> extraVars = Map.of();
            if (!tail.isEmpty()) {
                String[] parts = tail.split("\\s+");
                Map<String, Object> map = new HashMap<>(parts.length + 1);
                map.put("args", tail);
                for (int i = 0; i < parts.length; i++) map.put("arg" + (i + 1), parts[i]);
                extraVars = map;
            }
            mgr.openChild(session, id, extraVars);
            return;
        }
        if (session.committing) session.committed = true;
        session.aside = true;
        String screenTarget = tail.isEmpty() ? id : id + " " + tail;
        if (!mgr.screens().open(mgr.plugin(), session.player, channel, screenTarget, DialogSessionManager.copyNonNull(session.variables), () -> {
            mgr.scheduler().runHereOrForEntity(session.player, () -> {
                session.aside = false;
                mgr.render(session, true);
            }, null);
        })) {
            session.aside = false;
            mgr.error(session, DialogMessages.resolve(mgr.registry().messages(), session.player, session.player.locale(),
                    DialogMessages.KEY_UNKNOWN_SCREEN, "commands.failed", "", Map.of("screen", reference)));
        }
    }

    void page(DialogSessionManager.Session session, String value) {
        var parts = value.strip().split("\\s+", 2);
        var direction = parts[0];
        if (parts.length == 2) {
            int old = session.pages.getOrDefault(parts[1], 0);
            int next;
            switch (direction) {
                case "next" -> next = old == Integer.MAX_VALUE ? old : old + 1;
                case "prev" -> next = Math.max(0, old - 1);
                default -> {
                    try {
                        int parsed = Integer.parseInt(direction);
                        if (parsed < 1) throw new NumberFormatException();
                        next = parsed - 1;
                    } catch (NumberFormatException invalid) {
                        mgr.error(session, DialogMessages.resolve(mgr.registry().messages(), session.player, session.player.locale(),
                                DialogMessages.KEY_UNKNOWN_PAGE, "commands.failed", "", Map.of("page", direction)));
                        return;
                    }
                }
            }
            session.pages.put(parts[1], next);
        } else {
            var list = List.copyOf(session.compiled.spec().pages().keySet());
            int index = list.indexOf(session.page);
            if (!direction.equals("next") && !direction.equals("prev") && !list.contains(direction)) {
                mgr.error(session, DialogMessages.resolve(mgr.registry().messages(), session.player, session.player.locale(),
                        DialogMessages.KEY_UNKNOWN_PAGE, "commands.failed", "", Map.of("page", direction)));
                return;
            }
            session.page = switch (direction) {
                case "next" -> list.get(Math.min(index + 1, list.size() - 1));
                case "prev" -> list.get(Math.max(index - 1, 0));
                default -> direction;
            };
        }
        mgr.render(session, true);
    }
}
