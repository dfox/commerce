import { responseError } from "../../apiError";
import i18n, { apiFetch } from "../../i18n";

// The file goes as it is, and the server judges its type from its bytes
export async function uploadPhoto(file: File): Promise<string> {
  const response = await apiFetch("/admin/photos", {
    method: "POST",
    headers: { "Content-Type": file.type || "application/octet-stream" },
    body: file,
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.uploadPhoto"));
  }
  const uploaded: { id: string } = await response.json();
  return uploaded.id;
}
