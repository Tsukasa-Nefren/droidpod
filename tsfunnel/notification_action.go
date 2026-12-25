package main

import (
	"context"
	"encoding/json"
	"log"
)

// handleNotificationAction runs phone_notification_action. Dismissing a
// notification, or a button the app handles in the background, touches no
// screen and runs beside another client's work. Opening one brings an app to
// the front, so it takes the whole-screen lease. Which of the two a button is,
// only the phone can tell: it answers needs_screen, with nothing sent, and the
// call is made again with the lease.
func (a *App) handleNotificationAction(ctx context.Context, id any, args map[string]any, caller rpcCaller) map[string]any {
	const name = "phone_notification_action"
	action := toolActions[name].action
	withScreen := func() map[string]any {
		ttl := screenLeaseControlTTL
		if a.lease != nil && caller.ClientID != "" {
			release, held, conflict, err := a.acquireScreen(ctx, caller, name, screenControl, "", false)
			if err != nil {
				return errorResult(id, true, err)
			}
			if conflict != nil {
				log.Printf("[MCP] tools/call %s rejected: busy (client=%s, owner=%s)", name, caller.ClientID, conflict.OwnerID)
				return leaseBusyResult(id, true, conflict)
			}
			defer release(true)
			ttl = held
		}
		res, err := a.callPhoneRPCWithMeta(ctx, action, args, caller, ttl.Milliseconds())
		if err != nil {
			return errorResult(id, true, err)
		}
		text, failed := renderToolResult(res)
		return textResult(id, text, failed)
	}
	if args["action"] == "open" {
		return withScreen()
	}
	res, err := a.callPhoneRPCWithMeta(ctx, action, args, caller, 0)
	if err != nil {
		return errorResult(id, true, err)
	}
	var answer struct {
		Code string `json:"error_code"`
	}
	if json.Unmarshal(res, &answer) == nil && answer.Code == "needs_screen" {
		return withScreen()
	}
	text, failed := renderToolResult(res)
	return textResult(id, text, failed)
}
