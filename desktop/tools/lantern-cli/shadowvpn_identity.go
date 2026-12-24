// Shadow VPN addition to Lantern's CLI (radiance cmd/lantern), built by the Windows workflow:
// it copies radiance's cmd/lantern at the pinned version into the getlantern/lantern checkout,
// adds this file and registers the "identity" subcommand (patch-lantern-cli.sh), and builds the
// result as lantern.exe.
//
// Why: the Windows Lantern daemon (lanternd) gets no app options, so the device's IANA time zone
// and locale never reach it unless a client sets them. Lantern's own Windows app patches them
// over IPC after start-up (getlantern/lantern#9120): without the zone, the config API can
// classify an Iranian user who reaches it through relays as US and hand out servers that do not
// pass traffic in Iran. The Android app passes the same values as Opts.TimeZone / Opts.Locale.
// The stock CLI has no flag for these two settings.
//
//	lantern identity                         prints {"time_zone","locale","country"} as JSON
//	lantern identity <IANA zone> <locale>    sets them first (empty string leaves one as is)
package main

import (
	"context"
	"encoding/json"
	"fmt"

	"github.com/getlantern/radiance/common/settings"
	"github.com/getlantern/radiance/ipc"
)

type IdentityCmd struct {
	TimeZone string `arg:"positional" help:"IANA time zone, e.g. Asia/Tehran"`
	Locale   string `arg:"positional" help:"locale, e.g. fa_IR"`
}

func runIdentity(ctx context.Context, c *ipc.Client, cmd *IdentityCmd) error {
	updates := settings.Settings{}
	if cmd.TimeZone != "" {
		updates[settings.TimeZoneKey] = cmd.TimeZone
	}
	if cmd.Locale != "" {
		updates[settings.LocaleKey] = cmd.Locale
	}
	if len(updates) > 0 {
		if _, err := c.PatchSettings(ctx, updates); err != nil {
			return err
		}
	}
	s, err := c.Settings(ctx)
	if err != nil {
		return err
	}
	str := func(v any) string {
		if v == nil {
			return ""
		}
		return fmt.Sprintf("%v", v)
	}
	b, err := json.Marshal(map[string]string{
		"time_zone": str(s[settings.TimeZoneKey]),
		"locale":    str(s[settings.LocaleKey]),
		"country":   str(s[settings.CountryCodeKey]),
	})
	if err != nil {
		return err
	}
	fmt.Println(string(b))
	return nil
}
