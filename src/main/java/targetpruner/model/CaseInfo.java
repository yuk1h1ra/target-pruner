package targetpruner.model;

public record CaseInfo(int schemaVersion, String caseId, String caseName, long createdAt,
                       long updatedAt, long nextCaptureNo, String appVersion, String pairedOrigin,
                       String token) {}
