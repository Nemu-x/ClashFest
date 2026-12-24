package main

//#include "bridge.h"
import "C"

import (
	"cfa/native/reality"

	tlsC "github.com/metacubex/mihomo/component/tls"
	"github.com/metacubex/mihomo/log"
)

// defaultRealityClientVersion is the core's own default (core patch 0028), kept
// so that clearing the setting returns to it instead of the last value set in
// this process.
var defaultRealityClientVersion = tlsC.RealityClientVersion

// setRealityPolicy pushes the user-facing REALITY settings into the core:
// the Xray-style client version carried in the ClientHello (core patch 0001;
// empty or malformed keeps the core default) and the X25519MLKEM768 policy
// (core patch 0002: 0 auto, 1 always, 2 never). Process-global, like the age
// key: the service calls it right before loading a profile.
//
//export setRealityPolicy
func setRealityPolicy(version C.c_string, mlkem C.int) {
	defer guard("setRealityPolicy")()

	tlsC.RealityClientVersion = reality.ClientVersion(C.GoString(version), defaultRealityClientVersion)
	policy := tlsC.RealityMLKEMPolicy(mlkem)
	if policy < tlsC.RealityMLKEMAuto || policy > tlsC.RealityMLKEMOff {
		policy = tlsC.RealityMLKEMAuto
	}
	tlsC.SetRealityMLKEMPolicy(policy)

	log.Infoln("REALITY policy: client version %s, X25519MLKEM768 %s",
		reality.FormatVersion(tlsC.RealityClientVersion), reality.MLKEMPolicyName(int(policy)))
}

// setFingerprintPolicy decides what the generic client-fingerprint names mean (core patch 0045):
// 1 is modern, anything else compatibility. Set before a profile is loaded.
//
//export setFingerprintPolicy
func setFingerprintPolicy(policy C.int) {
	defer guard("setFingerprintPolicy")()
	tlsC.SetFingerprintPolicy(tlsC.FingerprintPolicy(policy))
}

// queryEffectiveFingerprint names the ClientHello that client-fingerprint name sends under the
// current policy, "chrome 155" for example; empty when the name stands for no browser hello.
//
//export queryEffectiveFingerprint
func queryEffectiveFingerprint(name C.c_string) *C.char {
	defer guard("queryEffectiveFingerprint")()
	return marshalString(tlsC.EffectiveFingerprint(C.GoString(name)))
}
