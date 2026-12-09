# The build stage runs natively and publishes a portable app, so multi-arch builds skip SDK emulation.
FROM --platform=$BUILDPLATFORM mcr.microsoft.com/dotnet/sdk:8.0 AS build
WORKDIR /src
COPY global.json CouchbaseDemo.csproj ./
RUN dotnet restore
COPY Program.cs ./
RUN dotnet publish -c Release --no-restore -o /out /p:UseAppHost=false

FROM mcr.microsoft.com/dotnet/aspnet:8.0
WORKDIR /app
# The app binds PORT itself. Clearing the image's port default stops ASP.NET warning about the override.
ENV ASPNETCORE_HTTP_PORTS= DOTNET_EnableDiagnostics=0
COPY --from=build /out/ .
USER $APP_UID
EXPOSE 8080
ENTRYPOINT ["dotnet", "CouchbaseDemo.dll"]
