async function loadOverview() {
  const target = document.getElementById("services");
  const updated = document.getElementById("updated");
  try {
    const response = await fetch("/api/v1/platform/overview", { headers: { Accept: "application/json" } });
    if (!response.ok) throw new Error("Platform API returned " + response.status);
    const data = await response.json();
    target.replaceChildren(...data.services.map(service => {
      const card = document.createElement("article");
      card.className = "service-card";
      const top = document.createElement("div");
      top.className = "service-top";
      const title = document.createElement("h3");
      title.textContent = service.name;
      const status = document.createElement("span");
      status.className = "status " + (service.status === "foundation" ? "foundation" : "");
      status.textContent = service.status;
      top.append(title, status);
      const detail = document.createElement("p");
      detail.textContent = service.status === "planned" ? "Not enabled in this release" : "Foundation endpoint available";
      card.append(top, detail);
      return card;
    }));
    updated.textContent = "Updated " + new Date(data.generatedAt).toLocaleTimeString();
  } catch (error) {
    target.textContent = "Unable to load platform status. Check that the API is running.";
    updated.textContent = "API unavailable";
    console.error(error);
  }
}
loadOverview();
