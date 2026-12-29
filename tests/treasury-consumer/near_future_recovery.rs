//! Black-box qualification source for a disposable copy of the provider crate.
//! Run the two ignored tests separately, with the same explicitly supplied journal path.

use std::{collections::BTreeMap, env, path::PathBuf};

use group_treasury::{
    Status,
    recovery::{
        Action, Authority, DurableTreasury, Genesis, GroupRevision, Operation, RecoveryError,
        RecoveryReceipt, VerifiedApproval, WalletSeed,
    },
};

const LEDGER: &str = "near-future-wallet-review";
const COORDINATOR: &str = "coordinator";
const PAYMENT_ID: &str = "alliance-payment";

#[test]
#[ignore = "phase 1 uses an explicitly supplied new disposable journal"]
fn record_with_lost_reply() -> Result<(), RecoveryError> {
    let mut treasury = DurableTreasury::create(journal_path(), genesis())?;
    treasury.commit("pilot", &transfer("fund-crew", "pilot", "crew", 40, 1), &[])?;

    let crew_funding = transfer("fund-alliance-crew", "crew", "alliance", 30, 1);
    assert_rejected(treasury.commit("moderator", &crew_funding, &[]), Status::Forbidden);
    treasury.commit("captain", &crew_funding, &[])?;
    treasury.commit(
        "steward",
        &transfer("fund-alliance-club", "club", "alliance", 50, 1),
        &[],
    )?;

    let payment = alliance_payment(PAYMENT_ID, 60, 1);
    let duplicate_seat = [
        approval(&payment, "crew", "captain"),
        approval(&payment, "crew", "captain"),
    ];
    assert_rejected(treasury.commit(COORDINATOR, &payment, &duplicate_seat), Status::Forbidden);
    assert_rejected(treasury.recover(COORDINATOR, PAYMENT_ID), Status::NotRecorded);

    assert_eq!(
        treasury.balances()?,
        BTreeMap::<String, u32>::from([
            ("pilot".into(), 10),
            ("crew".into(), 10),
            ("club".into(), 30),
            ("alliance".into(), 80),
            ("vendor".into(), 0),
        ]),
    );
    let distinct_seats = [
        approval(&payment, "club", "steward"),
        approval(&payment, "crew", "captain"),
    ];
    // The test transport discards a successful provider reply before the consumer sees it.
    let observed_receipt = treasury
        .commit(COORDINATOR, &payment, &distinct_seats)
        .map(|_| None::<RecoveryReceipt>)?;
    assert!(observed_receipt.is_none(), "payment remains unknown to the consumer");
    Ok(())
}

#[test]
#[ignore = "phase 2 reopens the phase 1 journal in a separate invocation"]
fn recover_after_restart() -> Result<(), RecoveryError> {
    let mut treasury = DurableTreasury::open(journal_path(), LEDGER)?;
    let payment = alliance_payment(PAYMENT_ID, 60, 1);
    let expected_balances: BTreeMap<String, u32> = BTreeMap::from([
        ("pilot".into(), 10),
        ("crew".into(), 10),
        ("club".into(), 30),
        ("alliance".into(), 20),
        ("vendor".into(), 60),
    ]);

    assert_rejected(treasury.recover("captain", PAYMENT_ID), Status::NotRecorded);
    let original = treasury.recover(COORDINATOR, PAYMENT_ID)?;
    assert_eq!(
        original,
        RecoveryReceipt {
            ledger_id: LEDGER.into(),
            actor: COORDINATOR.into(),
            operation: payment.clone(),
            revision: 1,
            balances: expected_balances.clone(),
        },
    );
    assert_eq!(treasury.balances()?, expected_balances);
    assert_eq!(treasury.revision("crew")?, 1);
    assert_eq!(treasury.commit(COORDINATOR, &payment, &[])?, original);

    let replacement = Operation {
        id: "replace-captain".into(),
        action: Action::SetSpender {
            group: "crew".into(),
            spender: Some("successor".into()),
            revision: 1,
        },
    };
    assert_eq!(treasury.commit("founder", &replacement, &[])?.revision, 2);
    assert_eq!(treasury.revision("crew")?, 2);
    assert_eq!(treasury.recover(COORDINATOR, PAYMENT_ID)?, original);
    assert_eq!(treasury.commit(COORDINATOR, &payment, &[])?, original);

    let changed_payment = alliance_payment(PAYMENT_ID, 10, 1);
    assert_rejected(treasury.commit(COORDINATOR, &changed_payment, &[]), Status::Conflict);

    let mut redirected = payment.clone();
    if let Action::Transfer { beneficiary, .. } = &mut redirected.action {
        *beneficiary = Some("club".into());
    }
    assert_rejected(treasury.commit(COORDINATOR, &redirected, &[]), Status::Conflict);

    let stale = alliance_payment("stale-seat", 5, 1);
    let stale_approvals = [
        approval(&stale, "club", "steward"),
        approval(&stale, "crew", "captain"),
    ];
    assert_rejected(treasury.commit(COORDINATOR, &stale, &stale_approvals), Status::Stale);

    let fresh = alliance_payment("fresh-payment", 5, 2);
    let revoked_approvals = [
        approval(&fresh, "club", "steward"),
        approval(&fresh, "crew", "captain"),
    ];
    assert_rejected(treasury.commit(COORDINATOR, &fresh, &revoked_approvals), Status::Forbidden);
    assert_rejected(treasury.commit(COORDINATOR, &fresh, &[]), Status::Forbidden);
    assert_rejected(
        treasury.commit("captain", &transfer("former-spender", "crew", "vendor", 5, 2), &[]),
        Status::Forbidden,
    );
    assert_rejected(
        treasury.commit(COORDINATOR, &transfer("club-debit", "club", "vendor", 15, 1), &[]),
        Status::Forbidden,
    );

    let excess = alliance_payment("exceeds-alliance-balance", 21, 2);
    let current_approvals = [
        approval(&excess, "club", "steward"),
        approval(&excess, "crew", "successor"),
    ];
    assert_rejected(treasury.commit(COORDINATOR, &excess, &current_approvals), Status::Insufficient);

    assert_eq!(treasury.balances()?, expected_balances);
    assert_eq!(treasury.revision("crew")?, 2);
    assert_eq!(treasury.recover(COORDINATOR, PAYMENT_ID)?, original);
    Ok(())
}

fn journal_path() -> PathBuf {
    let path = PathBuf::from(
        env::var_os("NF_TREASURY_RECOVERY_JOURNAL_PATH")
            .expect("set NF_TREASURY_RECOVERY_JOURNAL_PATH to the disposable journal path"),
    );
    assert!(path.is_absolute(), "supply an absolute disposable journal path");
    path
}

fn genesis() -> Genesis {
    Genesis {
        ledger_id: LEDGER.into(),
        wallets: vec![
            wallet("pilot", 50, Authority::Personal { owner: "pilot".into() }),
            wallet(
                "crew",
                0,
                Authority::Group { manager: "founder".into(), spender: Some("captain".into()) },
            ),
            wallet(
                "club",
                80,
                Authority::Group { manager: "club-founder".into(), spender: Some("steward".into()) },
            ),
            wallet(
                "alliance",
                0,
                Authority::Alliance {
                    coordinator: COORDINATOR.into(),
                    seats: vec!["club".into(), "crew".into()],
                },
            ),
            wallet("vendor", 0, Authority::Payee),
        ],
    }
}

fn wallet(id: &str, credits: u32, authority: Authority) -> WalletSeed {
    WalletSeed { id: id.into(), credits, authority }
}

fn transfer(id: &str, from: &str, to: &str, amount: u32, revision: u32) -> Operation {
    Operation {
        id: id.into(),
        action: Action::Transfer {
            from: from.into(),
            to: to.into(),
            amount,
            revision,
            beneficiary: None,
            group_revisions: Vec::new(),
        },
    }
}

fn alliance_payment(id: &str, amount: u32, crew_revision: u32) -> Operation {
    Operation {
        id: id.into(),
        action: Action::Transfer {
            from: "alliance".into(),
            to: "vendor".into(),
            amount,
            revision: 1,
            beneficiary: Some("alliance".into()),
            group_revisions: vec![
                GroupRevision { group: "club".into(), revision: 1 },
                GroupRevision { group: "crew".into(), revision: crew_revision },
            ],
        },
    }
}

fn approval<'a>(operation: &'a Operation, group: &'a str, approver: &'a str) -> VerifiedApproval<'a> {
    VerifiedApproval { group, approver, ledger_id: LEDGER, actor: COORDINATOR, operation }
}

#[track_caller]
fn assert_rejected(result: Result<RecoveryReceipt, RecoveryError>, expected: Status) {
    assert!(
        matches!(&result, Err(RecoveryError::Rejected(actual)) if *actual == expected),
        "expected {expected:?}, got {result:?}",
    );
}
