package fetchheaders

import "strings"

var allowlist = map[string]struct{}{
	"support-url": {}, "x-support-url": {}, "support_url": {},
	"profile-support-url": {}, "subscription-support-url": {}, "support": {},
	"profile-title": {}, "subscription-title": {}, "x-subscription-title": {},
	"display-name": {}, "x-display-name": {}, "subscription-display-name": {},
	"content-disposition":  {},
	"profile-web-page-url": {}, "subscription-web-page": {}, "x-subscription-web-page": {},
	"profile-update-interval": {}, "update-interval": {}, "x-profile-update-interval": {},
	"announce": {}, "announcement": {}, "x-announce": {}, "x-announcement": {},
	"announce-url": {}, "announcement-url": {}, "x-announce-url": {}, "x-announcement-url": {},
	"subscription-userinfo": {},
	"share-links":           {}, "share_links": {}, "x-share-links": {}, "x-share-links-policy": {},
	"x-hwid-active": {}, "x-hwid-not-supported": {}, "x-hwid-max-devices-reached": {}, "x-hwid-limit": {},
	// Operator policy headers consumed by SubscriptionMetadata.parseHeaders (TunStackResolver /
	// bypass-preset offer). They were missing here, so the 6h snapshot path parsed them as absent
	// and the policy only ever landed on a live GET.
	"x-network-stack": {}, "network-stack": {}, "x-networkstack": {}, "x-networkstack-enabled": {},
	"x-bypass-preset": {}, "bypass-preset": {}, "bypass_preset": {},
	"x-desync": {},
	"x-update-on-connect": {},
	"x-auto-connect":      {},
	"x-subscription-url":  {}, "x-subscription-fallback-url": {},
	"x-branding-enabled": {},
	"x-brand-name":       {}, "x-brand-tagline": {}, "x-brand-logo-url": {}, "x-brand-logo-light-url": {},
	"x-brand-accent-color": {}, "x-brand-website-url": {}, "x-brand-support-url": {},
	"x-brand-telegram-url": {}, "x-brand-bot-url": {}, "x-brand-privacy-url": {},
	"x-brand-terms-url": {}, "x-brand-help-url": {}, "x-brand-status-url": {},
	"x-brand-renew-url": {}, "x-brand-cabinet-url": {}, "x-brand-user-display-name": {},
	"x-brand-greeting": {}, "x-brand-hide-routing": {}, "x-brand-hide-global-mode": {},
	"x-brand-show-operator-tab": {}, "x-brand-lock-config-script": {},
	"x-brand-primary-proxy-group": {}, "x-brand-primaryproxygroup": {},
	"x-brand-proxy-group-layout": {}, "x-brand-proxygrouplayout": {},
}

func Filter(header map[string][]string) map[string]string {
	flat := make(map[string]string)
	for key, values := range header {
		lowerKey := strings.ToLower(key)
		if _, allowed := allowlist[lowerKey]; !allowed || len(values) == 0 {
			continue
		}
		flat[lowerKey] = strings.Join(values, ", ")
	}
	return flat
}
