# Mathematical limit of DVB-S2 recovery with no observations

## Scope

This note evaluates the proposed observation-free path: recover a live DVB-S2 programme using only mathematics and public standard structure, with no RF/IF/baseband measurement, no I/Q samples, and no other observation of the transmission.

This is an information-identifiability question, not a limitation of a particular matched-filter implementation.

## 1. Unknown QPSK payload

For QPSK, each transmitted symbol belongs to

\[
\mathcal{S}=\{A e^{j(\pi/4+k\pi/2)}:k=0,1,2,3\}.
\]

A sequence of \(N\) unconstrained QPSK symbols therefore has \(4^N=2^{2N}\) possible symbol sequences before channel coding and framing constraints are applied.

A matched filter computes a correlation between an observed sequence and a reference. If the observed sequence is absent, the correlation statistic is not defined. Replacing the observation by zero, a template, or a generated sequence would create an input; it would not recover the transmitted payload.

## 2. What the DVB-S2 standard does reveal

The standard supplies deterministic structure, including:
- allowed modulation constellations and mapping rules;
- PLHEADER/SOF and PLSC construction rules;
- pilot insertion rules when pilots are enabled;
- LDPC/BCH code constraints and frame formats;
- BBFRAME and MPEG-TS syntax.

These rules describe which sequences are valid and how to decode a measured sequence. They do not specify which valid payload the broadcaster selected at a particular time.

## 3. Why coding constraints do not identify the programme

Let \(C\subseteq\{0,1\}^m\) be the set of valid codewords permitted by the selected DVB-S2 coding mode. The code constraints reduce the candidate set from all bit strings to \(C\), but in general \(|C|>1\). With no channel observation, every codeword in \(C\) remains compatible with the available information.

Equivalently, if \(M\) is the unknown transmitted message and \(Z\) is the complete absence of a signal observation, then

\[
H(M\mid Z)=H(M).
\]

No estimator can select the broadcaster's actual message from this information alone with better-than-prior success probability.

## 4. What can be built without a signal observation

Software can still:
1. generate reference sequences from the DVB-S2 specification;
2. enumerate valid PLHEADER/PLSC and pilot patterns for selected modes;
3. validate the internal consistency of LDPC/BCH and framing implementations using published conformance vectors;
4. build a decoder that is ready to process observations later.

These are standards-model and decoder-validation tasks. They are not reception, field sensing, or live-TV recovery.

## 5. Minimum missing ingredient

To recover a live programme, at least one information-bearing observation of the current transmission must enter the system. It need not initially be a file: it could be a live stream of measured samples from a supported receiver interface. But mathematics cannot replace that measurement channel.

The existing adaptive matched-filter chain in this repository must therefore not be fed with self-generated templates as though they were received samples. A reference template is not an observation.
