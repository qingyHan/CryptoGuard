package com.crypto.collector.service;

final class CollectorLoadProfileApplier {

    private CollectorLoadProfileApplier() {
    }

    static ApplyResult apply(
            CollectorLoadProfileState previousState,
            CollectorLoadProfileState targetState,
            boolean forceApply,
            ProfileSwitcher switcher,
            ProfileCommitter committer) {
        if (!forceApply && !targetState.differsFrom(previousState)) {
            return new ApplyResult(false, false, false, false, null, null, null, null);
        }
        try {
            switcher.switchTo(targetState);
        } catch (Exception originalError) {
            return rollback(previousState, originalError, FailureStage.TARGET_SWITCH, switcher, committer);
        }
        try {
            committer.commit(targetState);
            return new ApplyResult(true, true, false, false, null, null, null, null);
        } catch (Exception originalError) {
            return rollback(previousState, originalError, FailureStage.TARGET_COMMIT, switcher, committer);
        }
    }

    private static ApplyResult rollback(
            CollectorLoadProfileState previousState,
            Exception originalError,
            FailureStage originalFailureStage,
            ProfileSwitcher switcher,
            ProfileCommitter committer) {
        try {
            switcher.switchTo(previousState);
        } catch (Exception rollbackError) {
            return new ApplyResult(
                    true,
                    false,
                    true,
                    false,
                    originalError,
                    rollbackError,
                    originalFailureStage,
                    FailureStage.ROLLBACK_SWITCH);
        }
        try {
            committer.commit(previousState);
            return new ApplyResult(
                    true,
                    false,
                    true,
                    true,
                    originalError,
                    null,
                    originalFailureStage,
                    null);
        } catch (Exception rollbackError) {
            return new ApplyResult(
                    true,
                    false,
                    true,
                    false,
                    originalError,
                    rollbackError,
                    originalFailureStage,
                    FailureStage.ROLLBACK_COMMIT);
        }
    }

    enum FailureStage {
        TARGET_SWITCH,
        TARGET_COMMIT,
        ROLLBACK_SWITCH,
        ROLLBACK_COMMIT
    }

    @FunctionalInterface
    interface ProfileSwitcher {
        void switchTo(CollectorLoadProfileState profile) throws Exception;
    }

    @FunctionalInterface
    interface ProfileCommitter {
        void commit(CollectorLoadProfileState profile) throws Exception;
    }

    record ApplyResult(
            boolean changed,
            boolean applied,
            boolean rollbackAttempted,
            boolean rollbackSucceeded,
            Exception originalError,
            Exception rollbackError,
            FailureStage originalFailureStage,
            FailureStage rollbackFailureStage) {
    }
}
